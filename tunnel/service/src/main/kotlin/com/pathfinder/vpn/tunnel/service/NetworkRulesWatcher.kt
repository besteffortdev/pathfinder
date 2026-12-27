/*
 * Wi-Fi rules (connect on untrusted Wi-Fi or mobile data, disconnect on trusted Wi-Fi), acting on
 * network changes, with PendingIntent network callbacks to wake a process that isn't running.
 *
 * A PendingIntent callback fires at once for a network that already matches, and Android drops it a
 * few seconds after it fires, so only the kind of network not in front is armed, as a one-shot
 * trigger that the next process start re-arms. FOREGROUND leaves out mobile data kept up behind
 * Wi-Fi. Limit: moving straight from one Wi-Fi network to another, with no mobile data in between,
 * wakes nothing; the rules act the next time the app runs.
 */
package com.pathfinder.vpn.tunnel.service

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.pathfinder.vpn.config.managed.ManagedPolicyRepository
import com.pathfinder.vpn.core.datastore.SettingsRepository
import com.pathfinder.vpn.core.model.ConnectionEvent
import com.pathfinder.vpn.core.model.NetworkRules
import com.pathfinder.vpn.core.model.RuleAction
import com.pathfinder.vpn.core.model.UnderlyingNetwork
import com.pathfinder.vpn.core.model.decide
import com.pathfinder.vpn.core.model.effectiveNetworkRules
import com.pathfinder.vpn.core.model.isActive
import com.pathfinder.vpn.tunnel.orchestrator.ConnectionManager
import com.pathfinder.vpn.tunnel.orchestrator.ConnectionRecorder
import com.pathfinder.vpn.tunnel.orchestrator.SystemVpnStatus
import com.pathfinder.vpn.tunnel.orchestrator.ssidOf
import com.pathfinder.vpn.tunnel.orchestrator.wifiNetworkCallback
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Settings → Automatic connection: connects on untrusted Wi-Fi or mobile data and disconnects on
 * trusted Wi-Fi. Acts when the network (or a rule) changes, not continuously, so a manual
 * Disconnect on an untrusted network holds until the next network.
 *
 * In the app's process a network callback follows the networks; while the process is dead,
 * PendingIntent callbacks start it ([NetworkRulesReceiver]), and [start] takes over.
 */
@Singleton
class NetworkRulesWatcher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    private val policy: ManagedPolicyRepository,
    private val connection: ConnectionManager,
    private val systemVpn: SystemVpnStatus,
    private val log: ConnectionRecorder,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val networks = MutableStateFlow<Map<Network, NetworkCapabilities>>(emptyMap())
    private var callback: ConnectivityManager.NetworkCallback? = null

    @OptIn(FlowPreview::class)
    fun start() {
        scope.launch {
            combine(settings.settings, policy.policy) { s, p -> Inputs(effectiveNetworkRules(s, p), p.allowUserDisconnect, p.disconnectOnTrustedWifi != null) }
                .distinctUntilChanged()
                .collectLatest { inputs ->
                    if (!inputs.rules.active) {
                        stopWatching()
                        return@collectLatest
                    }
                    startWatching()
                    coroutineScope {
                        launch {
                            networks.map { current(it).second.javaClass }.distinctUntilChanged().collectLatest { kind ->
                                // Once now, and again after Android has dropped a wake that just fired.
                                delay(ARM_MS)
                                armWakes(kind)
                                delay(REARM_MS)
                                armWakes(kind)
                            }
                        }
                        // Joining a network brings several callbacks in a row; act once it settles.
                        networks.map(::current).distinctUntilChanged().debounce(SETTLE_MS).collect { (key, network) ->
                            act(inputs, key, network)
                        }
                    }
                }
        }
    }

    private data class Inputs(val rules: NetworkRules, val mayDisconnect: Boolean, val managedDisconnect: Boolean)

    /** Ethernet wins (it is what Android uses), then Wi-Fi, then mobile data. */
    private fun current(all: Map<Network, NetworkCapabilities>): Pair<String, UnderlyingNetwork> {
        fun has(caps: NetworkCapabilities, transport: Int) = caps.hasTransport(transport)
        all.entries.firstOrNull { (_, c) -> !has(c, NetworkCapabilities.TRANSPORT_WIFI) && !has(c, NetworkCapabilities.TRANSPORT_CELLULAR) }
            ?.let { return "other:${it.key.networkHandle}" to UnderlyingNetwork.Other }
        all.entries.firstOrNull { (_, c) -> has(c, NetworkCapabilities.TRANSPORT_WIFI) }?.let { (network, caps) ->
            val ssid = context.ssidOf(caps)
            return "wifi:${network.networkHandle}:$ssid" to UnderlyingNetwork.Wifi(ssid)
        }
        all.keys.firstOrNull()?.let { return "mobile:${it.networkHandle}" to UnderlyingNetwork.Mobile }
        return "none" to UnderlyingNetwork.None
    }

    private fun act(inputs: Inputs, key: String, network: UnderlyingNetwork) {
        // Persisted, so a restart of the process (e.g. by the PendingIntent) does not act twice.
        // The boot count, because Android hands out the same network numbers again after a restart.
        val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)
        val acted = "$boot|${inputs.rules.hashCode()}|$key"
        if (prefs.getString(LAST, null) == acted) return
        prefs.edit().putString(LAST, acted).apply()
        val where = when (network) {
            is UnderlyingNetwork.Wifi -> network.ssid?.let { "Wi-Fi “$it”" } ?: "A Wi-Fi network (name hidden: location access)"
            UnderlyingNetwork.Mobile -> "Mobile data"
            else -> return
        }
        val active = connection.state.value.isActive
        when (inputs.rules.decide(network)) {
            RuleAction.CONNECT -> when {
                active -> Unit
                VpnService.prepare(context) != null -> rule("$where: can't connect before the VPN has been allowed once in the app")
                else -> try {
                    rule("$where: connecting")
                    connection.connectDefault()
                } catch (e: IllegalStateException) { // a background start Android refused
                    rule("$where: Android did not let the VPN start (${e.message})")
                }
            }
            RuleAction.DISCONNECT -> when {
                !active -> Unit
                systemVpn.state.value?.lockdown == true -> rule("$where is trusted, but Block connections without VPN is on: staying connected")
                !inputs.mayDisconnect && !inputs.managedDisconnect -> Unit
                else -> {
                    rule("$where is trusted: disconnecting")
                    connection.disconnect()
                }
            }
            RuleAction.NONE -> Unit
        }
    }

    private fun rule(text: String) = log.record(ConnectionEvent.Kind.RULE, null, null, text)

    private fun startWatching() {
        if (callback != null) return
        val registered = wifiNetworkCallback(
            onCapabilities = { network, caps -> networks.value = networks.value + (network to caps) },
            onLost = { network -> networks.value = networks.value - network },
        )
        callback = registered
        // NetworkRequest.Builder() asks for NOT_VPN by default: the networks under the VPN.
        connectivity.registerNetworkCallback(internet().build(), registered)
    }

    /** Arms a one-shot wake for the other kind of network than [kind] (why only that kind: see the file header). */
    private fun armWakes(kind: Class<out UnderlyingNetwork>) {
        val wanted = when (kind) {
            UnderlyingNetwork.Wifi::class.java -> listOf(NetworkCapabilities.TRANSPORT_CELLULAR)
            UnderlyingNetwork.Mobile::class.java -> listOf(NetworkCapabilities.TRANSPORT_WIFI)
            else -> WAKE_TRANSPORTS
        }
        WAKE_TRANSPORTS.forEachIndexed { index, transport ->
            try {
                if (transport in wanted) {
                    val request = internet().addCapability(NetworkCapabilities.NET_CAPABILITY_FOREGROUND).addTransportType(transport).build()
                    connectivity.registerNetworkCallback(request, wakeIntent(index))
                } else {
                    connectivity.unregisterNetworkCallback(wakeIntent(index))
                }
            } catch (e: RuntimeException) { // too many requests, or not registered: rules still work while the app runs
                Log.w(TAG, "Network wake $transport: ${e.message}")
            }
        }
    }

    private fun stopWatching() {
        callback?.let(connectivity::unregisterNetworkCallback)
        callback = null
        networks.value = emptyMap()
        WAKE_TRANSPORTS.indices.forEach { runCatching { connectivity.unregisterNetworkCallback(wakeIntent(it)) } }
        prefs.edit().remove(LAST).apply()
    }

    private fun internet() = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)

    /** Mutable (the system adds the network); one action per transport, as Connectivity matches registrations by Intent alone. */
    private fun wakeIntent(index: Int): PendingIntent = PendingIntent.getBroadcast(
        context,
        index,
        Intent(context, NetworkRulesReceiver::class.java).setAction("$WAKE_ACTION.$index"),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )

    private companion object {
        const val TAG = "NetworkRules"
        const val PREFS = "network_rules"
        const val LAST = "last_acted"
        const val SETTLE_MS = 1_500L
        const val ARM_MS = 1_000L
        const val REARM_MS = 10_000L
        const val WAKE_ACTION = "com.pathfinder.vpn.NETWORK_RULES_WAKE"
        val WAKE_TRANSPORTS = listOf(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_CELLULAR)
    }
}

/** Started by the network callbacks just to start the process, whose [NetworkRulesWatcher] decides; keeps it alive meanwhile. */
class NetworkRulesReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Handler(Looper.getMainLooper()).postDelayed({ pending.finish() }, KEEP_ALIVE_MS)
    }

    private companion object {
        const val KEEP_ALIVE_MS = 6_000L
    }
}
