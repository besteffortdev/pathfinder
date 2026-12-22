package com.pathfinder.vpn.tunnel.api

import com.pathfinder.vpn.core.model.Transport
import com.pathfinder.vpn.core.model.TransportEndpoints
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** A running relay (tunnel/transport): the engine sends to 127.0.0.1:[localPort]. */
interface Relay {
    val localPort: Int
    val mode: TransportEndpoints.Mode

    /** "wss://host[:port]", without the path (it may be the server's secret). */
    val server: String
    val target: String

    /** Notify the owner once and retire the bridge if this VPN's WebSocket closes. */
    fun requireStableSession(onLoss: () -> Unit): Boolean

    fun stats(): RelayStats

    /** The relay's latest failure, or "". */
    fun lastError(): String
    fun close()
}

/** Payload bytes each way, WebSockets opened and failed, and local connections refused (other apps) since the relay started. */
data class RelayStats(val txBytes: Long, val rxBytes: Long, val connects: Long, val failures: Long, val refused: Long = 0)

interface RelayFactory {
    /** Starts once the server accepted a WebSocket for [target], else throws why; [credentials] is "user:password" for basic auth. */
    suspend fun webSocket(
        transport: Transport.WebSocket,
        target: String,
        mode: TransportEndpoints.Mode,
        credentials: String?,
        protect: (Int) -> Boolean,
        /** Looks a name up on the network under the VPN (see [TunFdProvider.resolve]). */
        resolve: (String) -> List<java.net.InetAddress>,
    ): Relay
}

/** The relay of the running session, for Home. */
@Singleton
class RelayStatusSource @Inject constructor() {
    private val _active = MutableStateFlow<Relay?>(null)
    val active: StateFlow<Relay?> = _active.asStateFlow()

    fun started(relay: Relay) {
        _active.value = relay
    }

    fun stopped(relay: Relay) {
        _active.update { if (it === relay) null else it }
    }
}
