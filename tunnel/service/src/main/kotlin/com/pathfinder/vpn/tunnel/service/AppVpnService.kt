package com.pathfinder.vpn.tunnel.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.DnsResolver
import android.net.IpPrefix
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.InetAddresses
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.os.Process
import android.system.OsConstants
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.pathfinder.vpn.config.managed.ManagedPolicyRepository
import com.pathfinder.vpn.core.datastore.SettingsRepository
import com.pathfinder.vpn.core.model.AppIcon
import com.pathfinder.vpn.core.model.AppSettings
import com.pathfinder.vpn.core.model.FilterPolicy
import com.pathfinder.vpn.core.model.TunnelState
import com.pathfinder.vpn.core.model.effectiveAppIcon
import com.pathfinder.vpn.tunnel.api.RouteCalculator
import com.pathfinder.vpn.tunnel.api.TunAddressSource
import com.pathfinder.vpn.tunnel.api.TunConfig
import com.pathfinder.vpn.core.model.ConnectionEvent
import com.pathfinder.vpn.tunnel.orchestrator.ConnectionManager
import com.pathfinder.vpn.tunnel.orchestrator.ConnectionRecorder
import com.pathfinder.vpn.tunnel.orchestrator.HostTun
import com.pathfinder.vpn.tunnel.orchestrator.NetworkMonitor
import com.pathfinder.vpn.tunnel.orchestrator.SystemVpn
import com.pathfinder.vpn.tunnel.orchestrator.SystemVpnStatus
import com.pathfinder.vpn.tunnel.orchestrator.TunnelHost
import com.pathfinder.vpn.tunnel.orchestrator.TunnelSession
import com.pathfinder.vpn.tunnel.packet.BlockingTun
import com.pathfinder.vpn.tunnel.packet.BlocklistStore
import com.pathfinder.vpn.tunnel.packet.SinkDnsGate
import com.pathfinder.vpn.tunnel.packet.CompiledPolicy
import com.pathfinder.vpn.tunnel.packet.ConnectivityUidResolver
import com.pathfinder.vpn.tunnel.packet.DohClient
import com.pathfinder.vpn.tunnel.packet.DomainSet
import com.pathfinder.vpn.tunnel.packet.FilterPolicySource
import com.pathfinder.vpn.tunnel.packet.PacketFilter
import com.pathfinder.vpn.tunnel.packet.PacketPipeline
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.net.InetAddress
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/** The only VpnService. Owns the tun and the foreground notification. */
@AndroidEntryPoint
class AppVpnService : VpnService(), HostTun {
    @Inject lateinit var session: TunnelSession
    @Inject lateinit var connectionManager: ConnectionManager

    @Inject internal lateinit var host: VpnServiceHost
    @Inject lateinit var policy: ManagedPolicyRepository
    @Inject lateinit var systemVpn: SystemVpnStatus
    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var alwaysOnRecovery: AlwaysOnRecovery

    private val scope = MainScope()
    /** For the notification: a discreet app icon hides what the app is (design section 10.2). */
    @Volatile private var settings = AppSettings()
    @Volatile private var sessionJob: Job? = null // written on the main thread only
    @Inject lateinit var filterSource: FilterPolicySource
    @Inject lateinit var blocklists: BlocklistStore

    private var tun: ParcelFileDescriptor? = null // guarded by this
    private var stopped = false                   // guarded by this
    private var pipeline: PacketPipeline? = null  // guarded by this
    private var blocking: BlockingTun? = null     // guarded by this
    @Inject internal lateinit var networks: ConnectivityNetworkMonitor
    /** The filter the current tun was built with; null without a tun or on the blocking tun. Guarded by this. */
    private var appliedFilter: FilterPolicy? = null
    /** The DNS servers of the filtered tun, which lookups may reach when the firewall blocks by default. */
    private var filterDns: List<String> = emptyList()
    @Volatile private var latestFilter: FilterPolicy? = null
    @Volatile private var foreground = false
    @Inject internal lateinit var connectionLog: ConnectionRecorder
    @Inject lateinit var tunAddresses: TunAddressSource
    /** What the packet size check works on: the current tun's pipeline; null without one. */
    private val packetSize = MutableStateFlow<PacketSizeTarget?>(null)

    override fun onCreate() {
        super.onCreate()
        host.service = this
        systemVpn.refresher = ::reportSystemVpn
        notificationManager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.service_channel_status), NotificationManager.IMPORTANCE_LOW),
        )
        // Read before the first notification; DataStore has it in memory once the app has started.
        settings = runBlocking { settingsRepository.settings.first() }
        scope.launch {
            // The policy decides whether the notification offers Disconnect, and may force the icon.
            combine(connectionManager.state, policy.policy, settingsRepository.settings) { state, _, latest ->
                settings = latest
                state
            }.collect { state ->
                if (foreground) notificationManager.notify(NOTIFICATION_ID, buildNotification(state))
            }
        }
        followFilterPolicy()
        followPacketSize()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android 14+ requires the VPN service in the foreground with type systemExempted.
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(connectionManager.state.value), type)
        foreground = true
        reportSystemVpn()

        if (intent?.action == ACTION_DISCONNECT) {
            // From a notification posted before allow_user_disconnect was turned off.
            if (policy.policy.value.allowUserDisconnect) connectionManager.disconnect()
        } else {
            // Also the always-on entry point: the system starts us with action android.net.VpnService.
            host.service = this
            startSession()
        }
        return START_NOT_STICKY
    }

    /** (Re)brings up the pending target here; VpnServiceHost calls it directly while running, as a new foreground start may be refused. */
    internal fun startSession() {
        scope.launch {
            synchronized(this@AppVpnService) { stopped = false }
            sessionJob?.cancel()
            sessionJob = scope.launch { session.start(this@AppVpnService) }
        }
    }

    /** Tears the tunnel down now: the system stays bound while the tun is open, so stopService() alone never reaches onDestroy(). */
    internal fun shutdown() {
        foreground = false
        sessionJob?.cancel()
        synchronized(this) {
            stopped = true
            stopPipeline()
            tun?.close()
            tun = null
        }
        tunAddresses.set(emptyList())
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private var verificationHosts = emptyList<InetAddress>() // guarded by this

    override suspend fun awaitDataPath(): Boolean {
        val (packets, hosts) = synchronized(this) { (pipeline ?: return false) to verificationHosts }
        // Only decrypted traffic on this tun counts. Try the routed DNS servers to elicit
        // traffic on a quiet device: a query, which passes the firewall's "Block everything else",
        // and a ping, which doesn't (ICMP has no owner) but may be all the server answers.
        val queries = hosts.map(::DnsProbe)
        return try {
            withTimeoutOrNull(6_000L) {
                var attempt = 0
                while (!packets.returnedTraffic) {
                    if (synchronized(this@AppVpnService) { pipeline !== packets }) return@withTimeoutOrNull false
                    if (hosts.isNotEmpty() && attempt % 10 == 0) {
                        val turn = (attempt / 10) % hosts.size
                        withContext(Dispatchers.IO) {
                            queries[turn].send()
                            PacketSizeProbe(hosts[turn]).sendEcho()
                        }
                    }
                    delay(100)
                    attempt++
                }
                synchronized(this@AppVpnService) { pipeline === packets }
            } == true
        } finally {
            queries.forEach { it.close() }
        }
    }

    /** Called on the engine's thread with [config] already merged with the profile and the managed policy. */
    override fun establish(config: TunConfig): ParcelFileDescriptor = open(config, filtered = true)

    /** Opens the tun; with a packet filter the engine gets one end of a socketpair and [PacketPipeline] sits in between. */
    private fun open(requested: TunConfig, filtered: Boolean): ParcelFileDescriptor {
        // After every merge, so a profile's or the policy's DNS cannot bring a real resolver back.
        val config = if (requested.sinkDns) requested.withSinkDns() else requested
        val filter = if (filtered) latestFilter ?: runBlocking { filterSource.policy.first() } else FilterPolicy()
        val builder = Builder().setSession(config.sessionName).setMetered(false)
        config.addresses.forEach { val (address, prefix) = it.toCidr(); builder.addAddress(address, prefix) }
        val routes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            config.excludedRoutes.forEach { val (address, prefix) = it.toRoute(); builder.excludeRoute(IpPrefix(address, prefix)) }
            config.routes
        } else {
            RouteCalculator.subtract(config.routes, config.excludedRoutes)
        }
        routes.forEach { val (address, prefix) = it.toRoute(); builder.addRoute(address, prefix) }
        applyApps(builder, config)
        // Mode A: a filtering resolver replaces the profile's DNS, except on a tun that answers none
        // or one the packet filter can't sit on (the engine's own resolver is then the only one).
        val dns = if (requested.sinkDns || requested.requiresTun) config.dnsServers else filter.dnsServers.ifEmpty { config.dnsServers }
        dns.forEach { builder.addDnsServer(it) }
        config.searchDomains.forEach { builder.addSearchDomain(it) }
        config.mtu?.let { builder.setMtu(it) }
        if (config.allowUnroutedFamilies) {
            builder.allowFamily(OsConstants.AF_INET)
            builder.allowFamily(OsConstants.AF_INET6)
        }
        synchronized(this) {
            check(!stopped) { "The VPN service is stopping" }
            val before = networks.vpnLinks.current.value
            val fd = builder.establish() ?: error("VPN permission not granted")
            pendingRoutes.replaced(before)
            packetSize.value = null
            pipeline?.stop()
            pipeline = null
            blocking?.stop()
            blocking = null
            tun?.close()
            tun = fd
            appliedFilter = if (filtered && !requested.requiresTun) filter else null
            if (filtered) filterDns = dns
            tunAddresses.set(if (filtered) config.addresses else emptyList())
            reportSystemVpn()
            if (!filtered) {
                // The kill switch's tun: answer the engines' own lookups, drop everything else.
                if (requested.sinkDns) blocking = BlockingTun(fd, sinkGate(), ::resolveOutside).also { it.start() }
                return fd
            }
            // The packet size check needs the pipeline too (its MSS clamp), even with nothing to filter.
            val adjust = settings.adjustPacketSize && !requested.requiresTun && !requested.sinkDns
            if (!filter.usesPacketFilter && !adjust && !requested.verifyDataPath) return fd
            if (requested.requiresTun) {
                Log.w(TAG, "${config.sessionName}: this engine needs the tun itself; firewall and ad blocking are off for this connection")
                return fd
            }
            val packets = PacketPipeline(
                fd,
                PacketFilter(compile(filter, blocklists.domains.value), ConnectivityUidResolver(this)),
                filter.dohUrl?.let(::DohClient),
            )
            verificationHosts = if (requested.verifyDataPath) {
                pingTargets(dns + config.dnsServers, config.routes, config.excludedRoutes)
            } else emptyList()
            pipeline = packets
            packets.start()
            if (filter.usesPacketFilter) {
                Log.i(TAG, "Packet filter on: ${filter.rules.size} rules${if (filter.blockByDefault) ", block by default" else ""}, DNS ${if (filter.dohUrl != null) "over HTTPS" else "as configured"}")
            }
            if (adjust) {
                // The tun's DNS first, then the engine's own (Mode A's may be answered locally).
                val targets = pingTargets(dns + config.dnsServers, routes = config.routes, excluded = config.excludedRoutes)
                packetSize.value = PacketSizeTarget(packets, config.sessionName, targets, config.mtu ?: DEFAULT_TUN_MTU)
            }
            return packets.engineEnd
        }
    }

    private fun compile(filter: FilterPolicy, blocklist: DomainSet) = CompiledPolicy(
        filter, blocklist, ownUid = Process.myUid(), dnsServers = filterDns,
    ) { pkg ->
        try {
            packageManager.getPackageUid(pkg, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    /** Applies rule and list changes to the running filter; filter on/off or a new DNS server restarts the session. */
    private fun followFilterPolicy() {
        scope.launch(Dispatchers.Default) {
            combine(filterSource.policy, blocklists.domains) { policy, domains -> policy to domains }.collect { (policy, domains) ->
                latestFilter = policy
                val restart = synchronized(this@AppVpnService) {
                    pipeline?.filter?.policy = compile(policy, domains)
                    val applied = appliedFilter
                    applied != null && tun != null &&
                        (applied.usesPacketFilter != policy.usesPacketFilter || applied.dnsServers != policy.dnsServers || applied.dohUrl != policy.dohUrl)
                }
                if (restart) {
                    Log.i(TAG, "Filter settings changed: reconnecting")
                    session.keepTarget()
                    startSession()
                }
            }
        }
    }

    /** Checks packet sizes once connected and after each network change, clamping MSS when large packets are lost; no reconnect. */
    private fun followPacketSize() {
        scope.launch(Dispatchers.Default) {
            combine(connectionManager.state, packetSize, networks.changes) { state, target, _ ->
                target.takeIf { state is TunnelState.Connected }
            }.collectLatest { target ->
                if (target == null) return@collectLatest
                delay(PACKET_SIZE_DELAY_MS) // let a new network settle; also coalesces changes
                withContext(Dispatchers.IO) { checkPacketSize(target) }
            }
        }
    }

    private fun checkPacketSize(target: PacketSizeTarget) {
        if (target.hosts.isEmpty()) {
            Log.i(TAG, "${target.name}: packet size not checked: no DNS server inside the tunnel to ping")
            return
        }
        for (host in target.hosts) {
            val found = PacketSizeProbe(host).run(target.top) ?: continue
            if (packetSize.value !== target) return // the tun was rebuilt meanwhile
            val limit = if (found >= target.top) 0 else found
            val address = host.hostAddress
            if (limit == target.pipeline.mtuLimit) {
                Log.i(TAG, "${target.name}: packet size checked with $address: ${if (limit == 0) "$found bytes get through" else "still $limit bytes"}")
                return
            }
            target.pipeline.mtuLimit = limit
            connectionLog.record(
                ConnectionEvent.Kind.PACKET_SIZE, target.name, null,
                if (limit == 0) {
                    "packets of ${target.top} bytes get through again: TCP segment size back to normal"
                } else {
                    "packets over $limit bytes are lost on this network (checked with $address): TCP segments limited to ${limit - 40} bytes"
                },
            )
            return
        }
        Log.i(TAG, "${target.name}: packet size not checked: ${target.hosts.joinToString { it.hostAddress.orEmpty() }} answer no pings")
    }

    private fun stopPipeline() {
        synchronized(this) {
            packetSize.value = null
            pipeline?.stop()
            pipeline = null
            blocking?.stop()
            blocking = null
            appliedFilter = null
        }
    }

    private fun sinkGate(dns: List<String> = emptyList()) = SinkDnsGate(
        (listOf(TunConfig.SINK_DNS_V4, TunConfig.SINK_DNS_V6) + dns).distinct()
            .mapNotNull { runCatching { InetAddresses.parseNumericAddress(it).address }.getOrNull() },
        Process.myUid(),
        ConnectivityUidResolver(this),
    )

    /** One raw DNS query on the network under the VPN; this app may use it, as it may protect sockets. */
    private fun resolveOutside(query: ByteArray, done: (ByteArray?) -> Unit) {
        val network = networks.underlying() ?: return done(null)
        try {
            DnsResolver.getInstance().rawQuery(
                network, query, DnsResolver.FLAG_EMPTY, Runnable::run, null,
                object : DnsResolver.Callback<ByteArray> {
                    override fun onAnswer(answer: ByteArray, rcode: Int) = done(answer)
                    override fun onError(error: DnsResolver.DnsException) {
                        Log.w(TAG, "Lookup outside the VPN failed: ${error.message}")
                        done(null)
                    }
                },
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "Lookup outside the VPN failed", e)
            done(null)
        }
    }

    /** Sets the allowed or disallowed apps; this app always stays inside, kill switch tun too, so Android updates the VPN in place. */
    private fun applyApps(builder: Builder, config: TunConfig) {
        fun apply(pkg: String, add: (String) -> Unit) = try {
            add(pkg)
        } catch (_: PackageManager.NameNotFoundException) {
            Log.i(TAG, "Split tunnel: $pkg is not installed")
        }
        if (config.allowedApps.isNotEmpty()) {
            (config.allowedApps + packageName).distinct().forEach { pkg -> apply(pkg) { builder.addAllowedApplication(it) } }
        } else {
            (config.disallowedApps - packageName).distinct().forEach { pkg -> apply(pkg) { builder.addDisallowedApplication(it) } }
        }
    }

    override fun block(config: TunConfig) {
        try {
            open(config, filtered = false)
        } catch (e: Exception) { // stopping, or consent revoked: nothing to block with
            Log.w(TAG, "Could not establish the blocking tun", e)
        }
    }

    override fun hold(): Boolean = synchronized(this) {
        val fd = tun ?: return false
        if (blocking != null) return true // already the blocking tun
        // Without a pipeline the engine had the tun itself and may have closed it on stop.
        val packets = pipeline ?: return false
        packetSize.value = null
        packets.stop()
        pipeline = null
        appliedFilter = null
        // The engines' lookups now go to this tun's DNS servers (no sinks on it): answer those.
        blocking = BlockingTun(fd, sinkGate(filterDns), ::resolveOutside).also { it.start() }
        Log.i(TAG, "Holding the tun in place: traffic blocked until the next tunnel is up")
        true
    }

    private val pendingRoutes by lazy { PendingRoutes(networks.vpnLinks.current) }

    override suspend fun awaitRoutes(): Boolean {
        val started = SystemClock.elapsedRealtime()
        val applied = withTimeoutOrNull(ROUTES_WAIT_MS) { pendingRoutes.await() } != null
        val took = SystemClock.elapsedRealtime() - started
        Log.i(TAG, if (applied) "Routes of ${networks.vpnLinks.current.value?.name} applied after $took ms" else "Android did not report the new routes within $took ms")
        return applied
    }

    override fun resolve(host: String): List<InetAddress> {
        // With a tun up, the default network is the VPN: its DNS may give an inside address.
        val network = networks.underlying()
            ?: if (hasTun) throw java.net.UnknownHostException("No network outside the VPN yet") else return super.resolve(host)
        return network.getAllByName(host).toList()
    }

    override val hasTun: Boolean
        get() = synchronized(this) { tun != null }

    override fun release() {
        synchronized(this) {
            stopPipeline()
            tun?.close()
            tun = null
        }
    }

    private fun reportSystemVpn() {
        systemVpn.state.value = SystemVpn(alwaysOn = isAlwaysOn, lockdown = isLockdownEnabled)
        alwaysOnRecovery.record(isAlwaysOn)
    }

    override fun onRevoke() {
        session.revoked()
        super.onRevoke()
    }

    override fun onDestroy() {
        scope.cancel()
        systemVpn.refresher = null
        synchronized(this) {
            stopPipeline()
            tun?.close()
            tun = null
        }
        tunAddresses.set(emptyList())
        if (host.service === this) host.service = null
        alwaysOnRecovery.record(false) // a normal end: nothing to recover
        session.hostDestroyed()
        super.onDestroy()
    }

    private val notificationManager: NotificationManager
        get() = getSystemService(NotificationManager::class.java)

    private fun buildNotification(state: TunnelState): Notification {
        val openApp = PendingIntent.getActivity(this, 0, openAppIntent(), PendingIntent.FLAG_IMMUTABLE)
        val disconnect = PendingIntent.getService(
            this,
            0,
            Intent(this, AppVpnService::class.java).setAction(ACTION_DISCONNECT),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val discreet = effectiveAppIcon(settings, policy.policy.value) != AppIcon.DEFAULT
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(if (discreet) R.drawable.ic_notification_neutral else R.drawable.ic_stat_vpn)
            .setContentTitle(if (discreet) settings.discreetNotificationText else state.label(this))
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .apply {
                if (policy.policy.value.allowUserDisconnect) addAction(0, getString(if (discreet) R.string.service_stop else R.string.service_disconnect), disconnect)
            }
            .build()
    }

    private companion object {
        const val CHANNEL_ID = "vpn_status"
        const val NOTIFICATION_ID = 1
        const val ACTION_DISCONNECT = "com.pathfinder.vpn.action.DISCONNECT"
        const val TAG = "AppVpnService"

        /** Android applies a new tun's routes in tens of milliseconds; this only bounds a lost report. */
        const val ROUTES_WAIT_MS = 3_000L
        const val PACKET_SIZE_DELAY_MS = 3_000L
        /** What Android gives a tun when the engine sets no MTU. */
        const val DEFAULT_TUN_MTU = 1500
    }
}

/** The pipeline of the current tun, and the hosts to ping through it (identity: one per tun). */
private class PacketSizeTarget(val pipeline: PacketPipeline, val name: String, val hosts: List<InetAddress>, val top: Int)

/** The launcher entry, or the App info entry (app/ manifest) while the launcher entry is hidden. */
internal fun Context.openAppIntent(): Intent = packageManager.getLaunchIntentForPackage(packageName)
    ?: Intent(Intent.ACTION_APPLICATION_PREFERENCES).setPackage(packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

internal fun TunnelState.label(context: Context): String = when (this) {
    TunnelState.Disconnected -> context.getString(R.string.service_disconnected)
    is TunnelState.Connecting -> context.getString(if (reconnecting) R.string.service_reconnecting else R.string.service_connecting)
    is TunnelState.Connected -> context.getString(R.string.service_connected)
    is TunnelState.FailingOver -> context.getString(R.string.service_failing_over)
    is TunnelState.Blocking -> context.getString(R.string.service_blocked)
    is TunnelState.Error -> context.getString(R.string.service_error, reason)
}

/** "10.0.0.2/32" -> ("10.0.0.2", 32); a bare address is a host route. */
private fun String.toCidr(): Pair<String, Int> {
    val address = substringBefore('/')
    val prefix = substringAfter('/', "").toIntOrNull() ?: if (':' in address) 128 else 32
    return address to prefix
}

/** "10.0.0.1/24" -> (10.0.0.0, 24): Builder.addRoute rejects a route with host bits set. */
private fun String.toRoute(): Pair<InetAddress, Int> {
    val bytes = InetAddresses.parseNumericAddress(substringBefore('/')).address
    val prefix = (substringAfter('/', "").toIntOrNull() ?: (bytes.size * 8)).coerceIn(0, bytes.size * 8)
    for (i in bytes.indices) {
        val keep = (prefix - i * 8).coerceIn(0, 8)
        bytes[i] = (bytes[i].toInt() and (0xFF shl (8 - keep))).toByte()
    }
    return InetAddress.getByAddress(bytes) to prefix
}

@Singleton
internal class VpnServiceHost @Inject constructor(
    @ApplicationContext private val context: Context,
) : TunnelHost {
    /** The running service, so [stop] can close its tun: see [AppVpnService.shutdown]. */
    @Volatile var service: AppVpnService? = null

    private val intent get() = Intent(context, AppVpnService::class.java)

    override fun start() {
        val running = service
        if (running != null) running.startSession() else ContextCompat.startForegroundService(context, intent)
    }

    override fun stop() {
        // Cleared first: a stopping service must not be reused by the next start().
        val running = service
        service = null
        running?.shutdown()
        context.stopService(intent)
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class ServiceModule {
    @Binds
    abstract fun tunnelHost(impl: VpnServiceHost): TunnelHost

    @Binds
    abstract fun networkMonitor(impl: ConnectivityNetworkMonitor): NetworkMonitor
}

/** Any non-VPN network with internet access: without one, failing over would be pointless. */
@Singleton
internal class ConnectivityNetworkMonitor @Inject constructor(@ApplicationContext context: Context) : NetworkMonitor {
    private val networks = mutableSetOf<Network>() // guarded by this
    private val capabilities = mutableMapOf<Network, NetworkCapabilities>() // guarded by this
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    override val available = MutableStateFlow(connectivity.activeNetwork != null)
    /** Counts networks appearing and going: a new underlying network for the VPN, maybe. */
    val changes = MutableStateFlow(0)

    val vpnLinks = VpnLinks()

    init {
        // NetworkRequest.Builder() asks for NOT_VPN by default.
        val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        connectivity.registerNetworkCallback(
            request,
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = update { add(network) }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    synchronized(this@ConnectivityNetworkMonitor) { capabilities[network] = caps }
                }
                override fun onLost(network: Network) = update {
                    remove(network)
                    capabilities.remove(network)
                }
            },
        )
        // Link properties arrive after ConnectivityService has applied the routes and DNS.
        val vpn = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        connectivity.registerNetworkCallback(
            vpn,
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = vpnLinks.available(network.networkHandle)

                override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                    vpnLinks.properties(network.networkHandle, properties.interfaceName)
                }

                override fun onLost(network: Network) = vpnLinks.lost(network.networkHandle)
            },
        )
    }

    /** The network the VPN most likely runs over, as Android picks it: validated, then Wi-Fi/Ethernet over mobile, then the newest. */
    fun underlying(): Network? = synchronized(this) {
        networks.reversed().maxByOrNull { network ->
            val caps = capabilities[network]
            val validated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            val cellular = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
            (if (validated) 2 else 0) + (if (cellular) 0 else 1)
        }
    }

    private fun update(change: MutableSet<Network>.() -> Unit) = synchronized(this) {
        networks.change()
        available.value = networks.isNotEmpty()
        changes.value += 1
    }
}
