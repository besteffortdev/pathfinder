package com.pathfinder.vpn.tunnel.orchestrator

import com.pathfinder.vpn.core.model.ConnectTarget
import com.pathfinder.vpn.core.model.Protocol
import com.pathfinder.vpn.core.model.SplitTunnel
import com.pathfinder.vpn.core.model.TunnelState
import com.pathfinder.vpn.tunnel.api.TunConfig
import com.pathfinder.vpn.tunnel.api.TunFdProvider
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What UI, widgets and the QS tile talk to. */
interface ConnectionManager {
    val state: StateFlow<TunnelState>

    /** Caller must already hold VPN consent (VpnService.prepare() == null). */
    fun connect(target: ConnectTarget)

    /** Connects to the target selected on Home. Same consent requirement as [connect]. */
    fun connectDefault()
    fun disconnect()
}

/** Starts and stops the VpnService that hosts the tun. Implemented in tunnel/service. */
interface TunnelHost {
    fun start()
    fun stop()
}

/** The service's tun as the orchestrator sees it: engines only get the [TunFdProvider] part. */
interface HostTun : TunFdProvider {
    /** Replaces the tun with one that routes traffic nowhere: the app kill switch (design 7.1). */
    fun block(config: TunConfig)

    /** Turns the running tun into the blocking one in place (a swap can leak DNS); false when it can't, then [block]. */
    fun hold(): Boolean = false

    /** Waits until Android reports the new tun's routes (false on timeout), so a health check can't pass over the open network. */
    suspend fun awaitRoutes(): Boolean = true

    /** Require a real packet back from this attempt's VPN engine, never a relay ping. */
    suspend fun awaitDataPath(): Boolean = false

    /** Closes the tun, so traffic flows outside the VPN again. */
    fun release()

    /** A tun is open: traffic is in a tunnel or blocked, not flowing outside the VPN. */
    val hasTun: Boolean
}

/** The VpnService side of the conversation with the orchestrator. */
interface TunnelSession {
    /** The service is up and in the foreground: bring up the pending target on its tun. */
    suspend fun start(tun: HostTun)

    /** Before a restart that isn't the user's (new filter settings): the next [start] runs the current target, not the default. */
    fun keepTarget()

    /** Android took the VPN away (onRevoke): end the session. */
    fun revoked()

    /** The service is gone (stopped, revoked or killed): release the engine. */
    fun hostDestroyed()
}

/** Settings and managed policy that shape a session, read at every connection attempt. */
data class TunnelPolicy(
    val killSwitch: Boolean = false,
    val blockOnStop: Boolean = false,
    /** Never end a session after a failure: plan the target again every RETRY_DELAY. */
    val alwaysReconnect: Boolean = false,
    /** Managed per-app split tunnel: replaces each profile's own when set. */
    val splitAppMode: SplitTunnel.AppMode? = null,
    val splitPackages: List<String> = emptyList(),
    /** Managed exclusions, added to each profile's own. */
    val excludedRoutes: List<String> = emptyList(),
    val allowLan: Boolean = false,
    /** Replaces every health check with an HTTP probe. */
    val healthCheckUrl: String? = null,
    val connectTimeoutSec: Int? = null,
    /** Null means every protocol. */
    val allowedProtocols: Set<Protocol>? = null,
)

/** Bound by config/managed, which knows the settings and the managed policy. */
fun interface TunnelPolicySource {
    suspend fun current(): TunnelPolicy
}

/** Whether a usable (non-VPN) network exists. Implemented in tunnel/service. */
interface NetworkMonitor {
    val available: StateFlow<Boolean>
}

/** Always-on and lockdown as the system reports them to the running service; null until it ran. */
data class SystemVpn(val alwaysOn: Boolean, val lockdown: Boolean)

@Singleton
class SystemVpnStatus @Inject constructor() {
    val state = MutableStateFlow<SystemVpn?>(null)

    /** Set by the running service: reads the system state again (Android tells nobody when it changes). */
    @Volatile var refresher: (() -> Unit)? = null

    fun refresh() {
        refresher?.invoke()
    }
}
