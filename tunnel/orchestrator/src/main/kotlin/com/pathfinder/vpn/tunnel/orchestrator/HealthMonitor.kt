package com.pathfinder.vpn.tunnel.orchestrator

import android.net.DnsResolver
import android.os.CancellationSignal
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import com.pathfinder.vpn.core.model.HealthCheck
import com.pathfinder.vpn.tunnel.api.EngineState
import com.pathfinder.vpn.tunnel.api.TunConfig
import com.pathfinder.vpn.tunnel.api.TunnelEngine
import com.pathfinder.vpn.tunnel.api.RouteCalculator
import java.io.IOException
import java.math.BigInteger
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URL
import java.time.Duration
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Design section 6.2: is the tunnel actually carrying traffic? */
internal interface HealthMonitor {
    /** Returns once [engine] proves healthy; throws when it fails. The caller bounds the time. */
    suspend fun verify(engine: TunnelEngine, check: HealthCheck)

    /** Suspends while [engine] stays healthy, checking [every] so often; returns why it is not. */
    suspend fun watch(engine: TunnelEngine, check: HealthCheck, every: kotlin.time.Duration, failuresAllowed: Int, failed: (String) -> Unit = {}): String
}

/** The connected profile's checks as the monitor last ran them. */
data class HealthStatus(
    val check: HealthCheck,
    /** The last check that passed; the connection's own check counts. */
    val lastPassed: Instant,
    /** Failed checks in a row. */
    val failures: Int,
    /** At this many failures in a row the connection counts as lost. */
    val failuresAllowed: Int,
    val nextCheckAt: Instant,
    /** Between checks. */
    val interval: Duration,
)

/** For Home: the running checks, null while nothing is connected. */
@Singleton
class HealthStatusSource @Inject constructor() {
    private val _status = MutableStateFlow<HealthStatus?>(null)
    val status: StateFlow<HealthStatus?> = _status.asStateFlow()

    internal fun publish(status: HealthStatus?) {
        _status.value = status
    }
}

/** Probes run from this app, whose traffic goes through the tunnel (see AppVpnService.establish). */
internal class DefaultHealthMonitor @Inject constructor(
    private val network: NetworkMonitor,
    private val source: HealthStatusSource,
) : HealthMonitor {
    /** Blocking probes run here, so a timeout never waits for them (a DNS lookup cannot be interrupted). */
    private val probes = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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

    override suspend fun watch(engine: TunnelEngine, check: HealthCheck, every: kotlin.time.Duration, failuresAllowed: Int, failed: (String) -> Unit): String {
        var failures = 0
        var lastPassed = Instant.now() // verify() has just passed
        val interval = every.toJavaDuration()
        try {
            while (true) {
                source.publish(HealthStatus(check, lastPassed, failures, failuresAllowed, Instant.now() + interval, interval))
                val ended = withTimeoutOrNull(every) { engine.state.first { it is EngineState.Failed } }
                if (ended is EngineState.Failed) return ended.reason
                // Nothing can get through without a network: that is not the server's fault.
                if (!network.available.value) {
                    failures = 0
                    continue
                }
                val healthy = when (check) {
                    HealthCheck.Handshake -> handshakeFresh(engine)
                    else -> probe(check)
                }
                if (healthy) {
                    failures = 0
                    lastPassed = Instant.now()
                } else {
                    failures++
                    Log.w(TAG, "${check.describe()}: failed ($failures of $failuresAllowed)")
                    failed("${check.describe()} failed ($failures of $failuresAllowed)")
                }
                if (failures >= failuresAllowed) return check.failureMessage()
            }
        } finally {
            source.publish(null)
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

    /** Bounded: a dead tunnel makes lookups hang far longer than the connect timeout. */
    private suspend fun probe(check: HealthCheck): Boolean = when (check) {
        HealthCheck.Handshake -> true
        // Android's resolver, never its cache: a cached answer would pass on a dead tunnel.
        is HealthCheck.DnsProbe -> withTimeoutOrNull(PROBE_TIMEOUT) { resolves(check.hostname) } ?: false
        is HealthCheck.HttpProbe -> withTimeoutOrNull(PROBE_TIMEOUT) { probes.async { answers(check) }.await() } ?: false
        is HealthCheck.Ping -> withTimeoutOrNull(PROBE_TIMEOUT) { probes.async { pings(check.host) }.await() } ?: false
    }

    /** Up to [PING_TRIES] ICMP echoes through the tunnel on an unprivileged ping socket; true at the first reply. */
    private fun pings(host: String): Boolean {
        val address = try {
            InetAddress.getByName(host)
        } catch (_: IOException) {
            return false
        }
        val v6 = address is Inet6Address
        val fd = try {
            Os.socket(if (v6) OsConstants.AF_INET6 else OsConstants.AF_INET, OsConstants.SOCK_DGRAM, if (v6) OsConstants.IPPROTO_ICMPV6 else OsConstants.IPPROTO_ICMP)
        } catch (e: ErrnoException) {
            Log.w(TAG, "No ping socket: ${e.message}")
            return false
        }
        val echoReply: Byte = if (v6) 129.toByte() else 0
        val buffer = ByteArray(1500)
        try {
            for (sequence in 1..PING_TRIES) {
                // type (echo request), code, checksum, identifier, sequence, payload
                val request = byteArrayOf(if (v6) 128.toByte() else 8, 0, 0, 0, 0, 0, 0, sequence.toByte()) + PING_PAYLOAD
                Os.sendto(fd, request, 0, request.size, 0, address, 0)
                val deadline = System.nanoTime() + PING_WAIT_MS * 1_000_000L
                while (true) {
                    val left = ((deadline - System.nanoTime()) / 1_000_000L).toInt()
                    if (left <= 0) break
                    val poll = StructPollfd().apply {
                        this.fd = fd
                        events = OsConstants.POLLIN.toShort()
                    }
                    if (Os.poll(arrayOf(poll), left) == 0) break
                    val n = Os.recvfrom(fd, buffer, 0, buffer.size, 0, null)
                    if (n > 0 && buffer[0] == echoReply) return true
                }
            }
            return false
        } catch (_: ErrnoException) {
            return false // e.g. unreachable while the tunnel is down
        } catch (_: java.net.SocketException) {
            return false
        } finally {
            try {
                Os.close(fd)
            } catch (_: ErrnoException) {
            }
        }
    }

    /** Through the app's default network, which is the tunnel (the app is not excluded from it). */
    private suspend fun resolves(hostname: String): Boolean = suspendCancellableCoroutine { cont ->
        val cancel = CancellationSignal()
        cont.invokeOnCancellation { cancel.cancel() }
        DnsResolver.getInstance().query(
            null,
            hostname,
            DnsResolver.FLAG_NO_CACHE_LOOKUP,
            Runnable::run,
            cancel,
            object : DnsResolver.Callback<List<InetAddress>> {
                override fun onAnswer(answer: List<InetAddress>, rcode: Int) {
                    if (cont.isActive) cont.resume(answer.isNotEmpty())
                }

                override fun onError(error: DnsResolver.DnsException) {
                    if (cont.isActive) cont.resume(false)
                }
            },
        )
    }

    private fun answers(check: HealthCheck.HttpProbe): Boolean = try {
        val connection = URL(check.url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = HTTP_TIMEOUT_MS
            connection.readTimeout = HTTP_TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.responseCode == check.expectStatus
        } finally {
            connection.disconnect()
        }
    } catch (_: IOException) {
        false
    } catch (_: IllegalArgumentException) { // malformed URL
        false
    }

    private companion object {
        const val TAG = "HealthMonitor"
        val NUDGE_WAIT = 10.seconds
        val PROBE_TIMEOUT = 10.seconds
        val HANDSHAKE_MAX_AGE: Duration = Duration.ofSeconds(180)
        const val HTTP_TIMEOUT_MS = 5_000
        const val PING_TRIES = 3
        const val PING_WAIT_MS = 1_500
        val PING_PAYLOAD = "pathfinder-health".toByteArray()
    }
}

private fun HealthCheck.describe() = when (this) {
    HealthCheck.Handshake -> "handshake"
    is HealthCheck.HttpProbe -> "HTTP $url"
    is HealthCheck.DnsProbe -> "DNS $hostname"
    is HealthCheck.Ping -> "ping $host"
}

private fun HealthCheck.failureMessage() = when (this) {
    HealthCheck.Handshake -> "The server stopped answering"
    is HealthCheck.HttpProbe -> "$url did not answer with $expectStatus"
    is HealthCheck.DnsProbe -> "$hostname could not be resolved"
    is HealthCheck.Ping -> "$host did not answer a ping"
}

/** A DNS server inside the tunnel, else an address in its first route, IPv4 before IPv6. */
internal fun TunConfig.nudgeTarget(): String? {
    dnsServers.firstOrNull()?.let { return it }
    val route = routes.firstOrNull { ':' !in it } ?: routes.firstOrNull() ?: return null
    if (!RouteCalculator.isCidr(route)) return null // also keeps getByName from looking up a name
    val address = InetAddress.getByName(route.substringBefore('/').trim()).address
    val bits = address.size * 8
    val prefix = route.substringAfter('/', "$bits").trim().toInt()
    if (prefix == 0) return if (bits == 32) "1.1.1.1" else "2606:4700:4700::1111"
    val network = BigInteger(1, address).shiftRight(bits - prefix).shiftLeft(bits - prefix)
    val host = (if (prefix >= bits - 1) network else network + BigInteger.ONE).toByteArray()
    return InetAddress.getByAddress(ByteArray(address.size) { host.getOrElse(host.size - address.size + it) { 0 } }).hostAddress
}
