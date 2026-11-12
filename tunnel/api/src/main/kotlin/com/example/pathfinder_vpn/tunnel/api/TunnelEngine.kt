package com.example.pathfinder_vpn.tunnel.api

import android.os.ParcelFileDescriptor
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.Protocol
import java.time.Instant
import kotlinx.coroutines.flow.StateFlow

interface TunnelEngine {
    val protocol: Protocol
    val state: StateFlow<EngineState>

    /** Must stay cancellable: never swallow CancellationException into the Result. */
    suspend fun start(profile: Profile, tun: TunFdProvider): Result<Unit>
    suspend fun stop()

    /** rx/tx and last handshake, for health checks. */
    suspend fun statistics(): EngineStats?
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
    /** Our own app bypasses the tunnel, so engines can reach servers while the kill switch blocks. */
    val bypassSelf: Boolean = false,
)

/**
 * Implemented by the one VpnService. Engines call [establish] after negotiating with the server
 * (callback style), not before.
 */
interface TunFdProvider {
    /** The provider keeps ownership of the returned descriptor and closes it on teardown. */
    fun establish(config: TunConfig): ParcelFileDescriptor
    fun protect(socketFd: Int): Boolean
}
