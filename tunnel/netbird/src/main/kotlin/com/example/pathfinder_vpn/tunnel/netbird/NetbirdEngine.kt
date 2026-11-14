package com.example.pathfinder_vpn.tunnel.netbird

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Log
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.secrets.SecretStore
import com.example.pathfinder_vpn.tunnel.api.EngineFiles
import com.example.pathfinder_vpn.tunnel.api.EngineState
import com.example.pathfinder_vpn.tunnel.api.EngineStats
import com.example.pathfinder_vpn.tunnel.api.ProtocolKey
import com.example.pathfinder_vpn.tunnel.api.SignInPrompts
import com.example.pathfinder_vpn.tunnel.api.SignInRequest
import com.example.pathfinder_vpn.tunnel.api.TunConfig
import com.example.pathfinder_vpn.tunnel.api.TunFdProvider
import com.example.pathfinder_vpn.tunnel.api.TunnelEngine
import com.example.pathfinder_vpn.tunnel.golib.GoLibrary
import com.example.pathfinder_vpn.tunnel.golib.android.Auth
import com.example.pathfinder_vpn.tunnel.golib.android.Client
import com.example.pathfinder_vpn.tunnel.golib.android.ConnectionListener
import com.example.pathfinder_vpn.tunnel.golib.android.DNSList
import com.example.pathfinder_vpn.tunnel.golib.android.EnvList
import com.example.pathfinder_vpn.tunnel.golib.android.ErrListener
import com.example.pathfinder_vpn.tunnel.golib.android.IFaceDiscover
import com.example.pathfinder_vpn.tunnel.golib.android.NetworkChangeListener
import com.example.pathfinder_vpn.tunnel.golib.android.PlatformFiles
import com.example.pathfinder_vpn.tunnel.golib.android.TunAdapter
import com.example.pathfinder_vpn.tunnel.golib.android.URLOpener
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.MessageDigest
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A NetBird mesh network (design 6.6) through NetBird's Android client in libgojni.so. The
 * client runs on its own thread until stopped; it asks for the tun (TunAdapter) once it has the
 * network map, and again through [NetworkChangeListener] when routes or addresses change.
 */
@Singleton
internal class NetbirdEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val secrets: SecretStore,
    private val prompts: SignInPrompts,
) : TunnelEngine {
    override val protocol = Protocol.NETBIRD
    private val _state = MutableStateFlow<EngineState>(EngineState.Idle)
    override val state: StateFlow<EngineState> = _state.asStateFlow()

    private var run: Run? = null // guarded by this

    override suspend fun start(profile: Profile, tun: TunFdProvider): Result<Unit> {
        stop()
        _state.value = EngineState.Connecting
        return try {
            val settings = profile.settings as? ProtocolSettings.Netbird ?: error("Not a NetBird profile")
            val setupKey = settings.setupKeyRef?.let { secrets.get(it) ?: error("The setup key is missing from secure storage") }
            withContext(Dispatchers.IO) {
                GoLibrary.load()
                GoLibrary.bind(context)
            }
            val next = Run(profile, settings, setupKey, tun)
            synchronized(this) { run = next }
            val config = next.connect()
            _state.value = EngineState.Connected(config)
            Result.success(Unit)
        } catch (e: CancellationException) {
            stop()
            throw e
        } catch (e: Exception) {
            stop()
            _state.value = EngineState.Failed(e.message ?: "NetBird could not start")
            Result.failure(e)
        } catch (e: LinkageError) { // libgojni.so missing for this ABI
            stop()
            _state.value = EngineState.Failed("NetBird is not available on this device (${e.message})")
            Result.failure(IOException(e))
        }
    }

    override suspend fun stop() {
        val old = synchronized(this) { run.also { run = null } } ?: return
        withContext(NonCancellable + Dispatchers.IO) { old.close() }
        _state.value = EngineState.Idle
    }

    /** No handshake to report: a mesh has many peers. Health is the session itself, or a probe. */
    override suspend fun statistics(): EngineStats? = null

    private fun report(from: Run, state: EngineState) {
        if (synchronized(this) { run === from }) _state.value = state
    }

    /** One NetBird session, from registration to Stop. */
    private inner class Run(
        private val profile: Profile,
        private val settings: ProtocolSettings.Netbird,
        private val setupKey: String?,
        private val tun: TunFdProvider,
    ) {
        private val dir = EngineFiles.dir(context, ENGINE, profile.id).apply { mkdirs() }
        private val configFile = File(dir, "config.json")
        private val files = object : PlatformFiles {
            override fun configurationFilePath() = configFile.path
            override fun stateFilePath() = File(dir, "state.json").path
            override fun cacheDir() = File(dir, "cache").apply { mkdirs() }.path
        }
        private val deviceName = settings.deviceName?.takeIf { it.isNotBlank() } ?: phoneName(context)
        private val connected = CompletableDeferred<TunConfig>()
        private val loginDone = CompletableDeferred<Unit>()
        private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        /** Tun rebuilds, one at a time and off NetBird's callback threads. */
        private val rebuilds = Executors.newSingleThreadExecutor { Thread(it, "netbird-tun") }
        @Volatile private var current: TunConfig? = null
        /** Logged in to the management server; connected once the tun exists too (either may come first). */
        @Volatile private var managementUp = false
        @Volatile private var closing = false

        private val adapter = object : TunAdapter {
            override fun configureInterface(address: String, addressV6: String, mtu: Long, dns: String, searchDomains: String, routes: String): Long {
                val config = NetbirdTun.config(profile.name, address, addressV6, mtu.toInt(), dns, searchDomains, routes)
                return establish(config).toLong()
            }

            override fun protectSocket(fd: Int) = tun.protect(fd)

            override fun updateAddr(address: String) = Unit // NetBird itself does nothing here yet
        }

        private val networkListener = object : NetworkChangeListener {
            // Routes changed: NetBird holds the new ones (GetTunSettings) and waits for a new tun.
            override fun onNetworkChanged(p0: String) = rebuild { config ->
                val wanted = client.tunSettings
                NetbirdTun.rerouted(config, wanted.routes, wanted.searchDomains)
            }

            override fun setInterfaceIP(p0: String) = rebuild { NetbirdTun.readdressed(it, p0, v6 = false) }
            override fun setInterfaceIPv6(p0: String) = rebuild { NetbirdTun.readdressed(it, p0, v6 = true) }
        }

        private val interfaces = object : IFaceDiscover {
            override fun iFaces(): String = phoneInterfaces()
        }

        private val listener = object : ConnectionListener {
            override fun onConnected() {
                Log.i(TAG, "${profile.name}: connected to the management server")
                managementUp = true
                current?.let(connected::complete)
            }
            override fun onConnecting() = Unit
            override fun onDisconnected() = Unit // NetBird reconnects on its own; a dead session ends run()
            override fun onDisconnecting() = Unit
            override fun onStateChanged(state: Long) = Unit
            override fun onAddressChanged(p0: String, p1: String) = Unit
            override fun onPeersListChanged(p0: Long) = Unit
        }

        /** The SSO sign-in, in the user's browser: NetBird waits for the redirect on a local port. */
        private val urlOpener = object : URLOpener {
            override fun open(url: String, userCode: String) {
                if (closing) return
                Log.i(TAG, "${profile.name}: sign-in needed")
                background.launch { prompts.show(SignInRequest.Web(profile.name, url, external = true)) { loginDone.await() } }
            }

            override fun onLoginSuccess() {
                loginDone.complete(Unit)
            }
        }

        private val client: Client = Client(Build.VERSION.SDK_INT.toLong(), deviceName, UI_VERSION, adapter, interfaces, networkListener)
        private val thread = Thread(::session, "netbird")

        suspend fun connect(): TunConfig {
            withContext(Dispatchers.IO) { register() }
            client.setConnectionListener(listener)
            thread.start()
            return connected.await()
        }

        /**
         * Writes the management URL into NetBird's config (created with a new WireGuard key on
         * first use) and, with a setup key, registers this device once per key and server.
         */
        private suspend fun register() {
            val auth = try {
                Auth(configFile.path, settings.managementUrl, null)
            } catch (e: Exception) {
                throw IOException("NetBird: ${e.message ?: "invalid management URL"}", e)
            }
            val key = setupKey ?: return
            val marker = File(dir, "registered")
            val stamp = sha256("${settings.managementUrl}\n$key")
            if (marker.isFile && marker.readText() == stamp) return
            val done = CompletableDeferred<Unit>()
            auth.loginWithSetupKeyAndSaveConfig(object : ErrListener {
                override fun onSuccess() { done.complete(Unit) }
                override fun onError(p0: Exception) { done.completeExceptionally(IOException("NetBird registration failed: ${p0.message}", p0)) }
            }, key, deviceName)
            done.await()
            marker.writeText(stamp)
            Log.i(TAG, "${profile.name}: registered with the setup key")
        }

        /** NetBird's main loop: logs in (SSO only when the server asks) and runs until [close]. */
        private fun session() {
            val failure = try {
                client.run(files, urlOpener, false, hostDns(), { }, EnvList())
                null
            } catch (e: Exception) {
                e.message ?: "NetBird stopped"
            }
            if (closing) return
            val reason = failure?.let { "NetBird: $it" } ?: "NetBird stopped"
            Log.w(TAG, "${profile.name}: $reason")
            connected.completeExceptionally(IOException(reason))
            report(this, EngineState.Failed(reason))
        }

        private fun establish(config: TunConfig): Int {
            // NetBird owns its descriptor (it closes the old one when given a new tun).
            val fd = tun.establish(config).dup().detachFd()
            current = config
            if (managementUp) connected.complete(config)
            return fd
        }

        private fun rebuild(change: (TunConfig) -> TunConfig) {
            if (closing) return
            rebuilds.execute {
                val config = current ?: return@execute
                try {
                    val fd = establish(change(config))
                    client.renewTun(fd.toLong())
                    if (connected.isCompleted) report(this, EngineState.Connected(current!!))
                } catch (e: Exception) {
                    Log.w(TAG, "${profile.name}: new routes not applied: ${e.message}")
                }
            }
        }

        fun close() {
            closing = true
            loginDone.complete(Unit)
            connected.completeExceptionally(IOException("Stopped"))
            client.removeConnectionListener()
            client.stop()
            thread.join(STOP_WAIT_MS)
            rebuilds.shutdownNow()
            background.cancel()
        }
    }

    /** The DNS servers of the networks outside the VPN, NetBird's fallback for names it doesn't serve. */
    private fun hostDns(): DNSList {
        val list = DNSList()
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return list
        @Suppress("DEPRECATION") // allNetworks: every network, not only the default one
        cm.allNetworks
            .filter { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == false }
            .flatMap { cm.getLinkProperties(it)?.dnsServers.orEmpty() }
            .mapNotNull { it.hostAddress?.substringBefore('%') }
            .distinct()
            .forEach { runCatching { list.add(it) } }
        return list
    }

    private fun phoneInterfaces(): String = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().joinToString("\n") { i ->
            NetbirdTun.interfaceLine(
                i.name, i.index, i.mtu, i.isUp, i.interfaceAddresses.any { it.broadcast != null }, i.isLoopback,
                i.isPointToPoint, i.supportsMulticast(),
                i.interfaceAddresses.mapNotNull { a ->
                    a.address.hostAddress?.let { "$it/${a.networkPrefixLength}" }?.takeIf { a.address is Inet4Address || '%' !in it }
                },
            )
        }
    } catch (e: Exception) {
        Log.w(TAG, "Listing interfaces failed: ${e.message}")
        ""
    }

    private fun sha256(text: String) =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val TAG = "NetBird"
        const val STOP_WAIT_MS = 5_000L
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class NetbirdModule {
    @Binds
    @IntoMap
    @ProtocolKey(Protocol.NETBIRD)
    abstract fun engine(impl: NetbirdEngine): TunnelEngine
}
