package com.pathfinder.vpn.tunnel.api

import android.os.ParcelFileDescriptor
import com.pathfinder.vpn.core.model.Profile
import com.pathfinder.vpn.core.model.Protocol
import java.net.InetAddress
import java.time.Instant
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.selects.select

interface TunnelEngine {
    val protocol: Protocol
    val state: StateFlow<EngineState>

    /** Completed once if this attempt's transport breaks, even during negotiation. */
    val transportLoss: Deferred<String>? get() = null

    /** Must stay cancellable: never swallow CancellationException into the Result. */
    suspend fun start(profile: Profile, tun: TunFdProvider): Result<Unit>
    suspend fun stop()

    /** rx/tx and last handshake, for health checks. */
    suspend fun statistics(): EngineStats?

    /** Most recently observed algorithm names for this session, if the engine reports them. */
    suspend fun algorithms(): List<String> = emptyList()
}

/** Race the current attempt only. A late callback from an old relay cannot cancel its successor. */
suspend fun <T> TunnelEngine.untilTransportLoss(onLoss: (String) -> T, action: suspend () -> T): T {
    val loss = transportLoss ?: return action()
    if (loss.isCompleted) return onLoss(loss.await())
    return coroutineScope {
        val work = async { action() }
        try {
            select {
                loss.onAwait { onLoss(it) }
                work.onAwait { if (loss.isCompleted) onLoss(loss.await()) else it }
            }
        } finally {
            work.cancel()
        }
    }
}

sealed interface EngineState {
    data object Idle : EngineState
    data object Connecting : EngineState
    data class Connected(val serverConfig: TunConfig) : EngineState
    data class Failed(val reason: String) : EngineState
}

data class EngineStats(val rxBytes: Long, val txBytes: Long, val lastHandshake: Instant?)

/** What an engine negotiated; the service merges NetworkOptions + policy on top before establishing. */
data class TunConfig(
    val sessionName: String,
    val addresses: List<String>,                 // CIDR
    val routes: List<String> = emptyList(),      // CIDR
    val dnsServers: List<String> = emptyList(),
    val searchDomains: List<String> = emptyList(),
    val mtu: Int? = null,
    /**
     * The platform blocks an address family (IPv4/IPv6) that has no address, route or DNS on the
     * tun. True lets that family bypass the tunnel instead, which is what a split tunnel wants.
     */
    val allowUnroutedFamilies: Boolean = false,
    /** Carved out of [routes]: these destinations bypass the tunnel. */
    val excludedRoutes: List<String> = emptyList(),
    /** When not empty, only these apps use the tunnel. */
    val allowedApps: List<String> = emptyList(),
    /** These apps bypass the tunnel. Android cannot mix this with [allowedApps]. */
    val disallowedApps: List<String> = emptyList(),
    /**
     * Nothing answers DNS on this tun (kill switch, IKEv2 reauthentication). Without a DNS server
     * Android sends every app's queries to the underlying network's resolver, even in lockdown, so
     * [withSinkDns] points them at an address inside the tun instead, where they go nowhere. On the
     * kill switch's tun the service answers this app's own queries there (BlockingTun).
     */
    val sinkDns: Boolean = false,
    /**
     * The engine needs the tun device itself (it reads its name and flags with tun ioctls), so the
     * service can't put the packet filter's socket in between: no firewall or ad blocking.
     */
    val requiresTun: Boolean = false,
    /** Observe decrypted return traffic before reporting a relayed VPN session connected. */
    val verifyDataPath: Boolean = false,
) {
    /** Replaces the DNS servers with sink addresses routed into this tun, one per routed family. */
    fun withSinkDns(): TunConfig {
        val families = routes.map { ':' in it }.toSet()
        val sinks = listOfNotNull(SINK_DNS_V4.takeIf { false in families }, SINK_DNS_V6.takeIf { true in families })
        return copy(
            dnsServers = sinks,
            searchDomains = emptyList(),
            // Host routes: a split tunnel's included routes may not cover the sinks.
            routes = (routes + sinks.map { if (':' in it) "$it/128" else "$it/32" }).distinct(),
            sinkDns = false,
        )
    }

    companion object {
        /** TEST-NET-1 (RFC 5737) and the IPv6 discard prefix (RFC 6666): never a real resolver. */
        const val SINK_DNS_V4 = "192.0.2.53"
        const val SINK_DNS_V6 = "100::53"
    }
}

/** Implemented by the one VpnService; engines call [establish] after negotiating with the server, not before. */
interface TunFdProvider {
    /** The provider keeps ownership of the returned descriptor and closes it on teardown. */
    fun establish(config: TunConfig): ParcelFileDescriptor
    fun protect(socketFd: Int): Boolean

    /** Looks [host] up on the network under the VPN (the VPN's DNS may give an inside address, a stale one, or nothing). */
    fun resolve(host: String): List<InetAddress> = InetAddress.getAllByName(host).toList()
}
