package com.example.pathfinder_vpn.tunnel.orchestrator

import com.example.pathfinder_vpn.core.model.HealthCheck
import com.example.pathfinder_vpn.tunnel.api.EngineState
import com.example.pathfinder_vpn.tunnel.api.TunConfig
import com.example.pathfinder_vpn.tunnel.api.TunnelEngine
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.time.Duration
import java.time.Instant
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Design section 6.2: is the tunnel actually carrying traffic? */
internal interface HealthMonitor {
    /** Returns once [engine] proves healthy; throws when it fails. The caller bounds the time. */
    suspend fun verify(engine: TunnelEngine, check: HealthCheck)

    /** Suspends while [engine] stays healthy; returns why it is not. */
    suspend fun watch(engine: TunnelEngine, check: HealthCheck): String
}

/** Probes run from this app, whose traffic goes through the tunnel (see AppVpnService.establish). */
internal class DefaultHealthMonitor @Inject constructor(private val network: NetworkMonitor) : HealthMonitor {
    override suspend fun verify(engine: TunnelEngine, check: HealthCheck) {
        val since = Instant.now().minusSeconds(1)
        var round = 0
        while (true) {
            (engine.state.value as? EngineState.Failed)?.let { error(it.reason) }
            when (check) {
                // An engine without statistics has no handshake to wait for: its start() is the check.
                HealthCheck.Handshake -> {
                    val stats = engine.statistics() ?: return
                    if (stats.lastHandshake?.isAfter(since) == true) return
                    // wireguard-go starts a handshake only when it has something to send.
                    if (round % 10 == 0) nudge(engine)
                    delay(500.milliseconds)
                }
                else -> {
                    if (probe(check)) return
                    delay(2.seconds)
                }
            }
            round++
        }
    }

    override suspend fun watch(engine: TunnelEngine, check: HealthCheck): String {
        var failures = 0
        while (true) {
            val failed = withTimeoutOrNull(CHECK_INTERVAL) { engine.state.first { it is EngineState.Failed } }
            if (failed is EngineState.Failed) return failed.reason
            // Nothing can get through without a network: that is not the server's fault.
            if (!network.available.value) {
                failures = 0
                continue
            }
            val healthy = when (check) {
                HealthCheck.Handshake -> handshakeFresh(engine)
                else -> probe(check)
            }
            failures = if (healthy) 0 else failures + 1
            if (failures >= FAILURES_BEFORE_LOST) return check.failureMessage()
        }
    }

    /** Handshakes renew every 2 minutes while traffic flows; an idle tunnel is nudged into one. */
    private suspend fun handshakeFresh(engine: TunnelEngine): Boolean {
        fun fresh(at: Instant?) = at != null && Duration.between(at, Instant.now()) < HANDSHAKE_MAX_AGE
        val stats = engine.statistics() ?: return true
        if (fresh(stats.lastHandshake)) return true
        nudge(engine)
        return withTimeoutOrNull(NUDGE_WAIT) {
            while (!fresh(engine.statistics()?.lastHandshake)) delay(500.milliseconds)
            true
        } ?: false
    }

    /** One byte to the discard port of an address inside the tunnel. */
    private suspend fun nudge(engine: TunnelEngine) {
        val config = (engine.state.value as? EngineState.Connected)?.serverConfig ?: return
        val target = config.nudgeTarget() ?: return
        withContext(Dispatchers.IO) {
            try {
                DatagramSocket().use { it.send(DatagramPacket(byteArrayOf(0), 1, InetAddress.getByName(target), 9)) }
            } catch (_: IOException) {
                // The handshake check decides; a failed send is not a verdict.
            }
        }
    }

    private suspend fun probe(check: HealthCheck): Boolean = withContext(Dispatchers.IO) {
        try {
            when (check) {
                HealthCheck.Handshake -> true
                is HealthCheck.HttpProbe -> {
                    val connection = URL(check.url).openConnection() as HttpURLConnection
                    try {
                        connection.connectTimeout = PROBE_TIMEOUT_MS
                        connection.readTimeout = PROBE_TIMEOUT_MS
                        connection.instanceFollowRedirects = false
                        connection.useCaches = false
                        connection.responseCode == check.expectStatus
                    } finally {
                        connection.disconnect()
                    }
                }
                is HealthCheck.DnsProbe -> InetAddress.getAllByName(check.hostname).isNotEmpty()
            }
        } catch (_: IOException) {
            false
        } catch (_: IllegalArgumentException) { // malformed URL
            false
        }
    }

    private companion object {
        val CHECK_INTERVAL = 30.seconds
        val NUDGE_WAIT = 10.seconds
        val HANDSHAKE_MAX_AGE: Duration = Duration.ofSeconds(180)
        const val FAILURES_BEFORE_LOST = 2
        const val PROBE_TIMEOUT_MS = 5_000
    }
}

private fun HealthCheck.failureMessage() = when (this) {
    HealthCheck.Handshake -> "The server stopped answering"
    is HealthCheck.HttpProbe -> "$url did not answer with $expectStatus"
    is HealthCheck.DnsProbe -> "$hostname could not be resolved"
}

/** A DNS server inside the tunnel, else an address in its first IPv4 route. */
internal fun TunConfig.nudgeTarget(): String? {
    dnsServers.firstOrNull()?.let { return it }
    val route = routes.firstOrNull { ':' !in it } ?: return null
    val prefix = route.substringAfter('/', "32").toIntOrNull() ?: return null
    if (prefix == 0) return "1.1.1.1"
    val parts = route.substringBefore('/').split('.').mapNotNull { it.toIntOrNull() }
    if (parts.size != 4) return null
    val network = parts.fold(0L) { acc, part -> (acc shl 8) or part.toLong() } and (0xFFFFFFFFL shl (32 - prefix))
    val host = if (prefix >= 31) network else network + 1
    return (3 downTo 0).joinToString(".") { ((host shr (it * 8)) and 0xFF).toString() }
}
