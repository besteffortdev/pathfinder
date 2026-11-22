package com.example.pathfinder_vpn.tunnel.orchestrator

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.TimedEndpoint
import com.example.pathfinder_vpn.core.model.timedEndpoint
import java.io.FileDescriptor
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Times each member's server for "fastest server first" groups, from outside the tunnel: every
 * socket is protected, so a running VPN doesn't carry (or block) the measure. TCP servers get a
 * TCP connect; UDP servers an ICMP echo, or a TCP connect to the same port (a refusal comes back
 * as fast as an answer). Best of [SAMPLES]; all members at once, [LIMIT] at most.
 *
 * [protect] returns false when the socket can't be kept out of the tunnel (then nothing is timed).
 */
internal class ServerTimer(
    private val protect: (Int) -> Boolean,
    /** On the network under the VPN: the VPN's own DNS may answer with an inside address. */
    private val lookup: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
) {
    private val sequence = AtomicInteger()
    suspend fun time(profiles: List<Profile>): List<Duration?> = coroutineScope {
        profiles.map { profile ->
            async(Dispatchers.IO) {
                val endpoint = profile.timedEndpoint() ?: return@async null
                val what = "${profile.name}: ${endpoint.host}:${endpoint.port} (${if (endpoint.tcp) "TCP" else "UDP"})"
                withTimeoutOrNull(LIMIT) {
                    val address = resolve(endpoint.host) ?: return@withTimeoutOrNull null.also { Log.i(TAG, "$what: the name doesn't resolve") }
                    // Blocking calls, each bounded by its own poll timeout.
                    async(Dispatchers.IO) { measure(endpoint, address) }.await()
                        .also { Log.i(TAG, "$what at ${address.hostAddress}: ${it?.let { t -> "${t.inWholeMicroseconds / 1000.0} ms" } ?: if (endpoint.tcp) "no TCP answer" else "no answer to pings or TCP"}") }
                }
            }
        }.awaitAll()
    }

    /** Through Android's resolver; a lookup can't be interrupted, so it is only waited for. */
    private suspend fun resolve(host: String): InetAddress? = coroutineScope {
        withTimeoutOrNull(RESOLVE_TIMEOUT) {
            async(Dispatchers.IO) { runCatching { lookup(host).firstOrNull() }.getOrNull() }.await()
        }
    }

    private fun measure(endpoint: TimedEndpoint, address: InetAddress): Duration? {
        if (endpoint.tcp) return sampled { connect(address, endpoint.port) }
        // UDP: whatever answers the first sample is used for all, so they compare.
        return sampled { ping(address) } ?: sampled { connect(address, endpoint.port) }
    }

    /** Null when the first sample gets nothing; else the best of [SAMPLES]. */
    private fun sampled(sample: () -> Duration?): Duration? {
        val first = sample() ?: return null
        return (listOf(first) + List(SAMPLES - 1) { sample() }.filterNotNull()).min()
    }

    private fun keepOutside(fd: FileDescriptor): Boolean = try {
        ParcelFileDescriptor.dup(fd).use { protect(it.fd) }
    } catch (_: Exception) {
        false
    }

    /** A TCP handshake, or its refusal: both are one round trip to the host. */
    private fun connect(address: InetAddress, port: Int): Duration? {
        val fd = try {
            Os.socket(if (address is Inet6Address) OsConstants.AF_INET6 else OsConstants.AF_INET, OsConstants.SOCK_STREAM, 0)
        } catch (_: ErrnoException) {
            return null
        }
        try {
            if (!keepOutside(fd)) return null
            Os.fcntlInt(fd, OsConstants.F_SETFL, Os.fcntlInt(fd, OsConstants.F_GETFL, 0) or OsConstants.O_NONBLOCK)
            val start = System.nanoTime()
            try {
                Os.connect(fd, address, port)
                return (System.nanoTime() - start).nanoseconds
            } catch (e: ErrnoException) {
                if (e.errno == OsConstants.ECONNREFUSED) return (System.nanoTime() - start).nanoseconds
                if (e.errno != OsConstants.EINPROGRESS) return null
            }
            val poll = StructPollfd().apply {
                this.fd = fd
                events = OsConstants.POLLOUT.toShort()
            }
            if (Os.poll(arrayOf(poll), SAMPLE_TIMEOUT_MS) == 0) return null
            val elapsed = (System.nanoTime() - start).nanoseconds
            // The outcome: a second connect says EISCONN when it worked, else the error.
            val outcome = try {
                Os.connect(fd, address, port)
                0
            } catch (e: ErrnoException) {
                e.errno
            }
            return elapsed.takeIf { outcome == 0 || outcome == OsConstants.EISCONN || outcome == OsConstants.ECONNREFUSED }
        } catch (e: Exception) {
            Log.d(TAG, "TCP timing of ${address.hostAddress}: ${e.message}")
            return null
        } finally {
            close(fd)
        }
    }

    /** One ICMP echo on an unprivileged ping socket; the kernel fills the id and checksum. */
    private fun ping(address: InetAddress): Duration? {
        val v6 = address is Inet6Address
        val fd = try {
            Os.socket(if (v6) OsConstants.AF_INET6 else OsConstants.AF_INET, OsConstants.SOCK_DGRAM, if (v6) OsConstants.IPPROTO_ICMPV6 else OsConstants.IPPROTO_ICMP)
        } catch (_: ErrnoException) {
            return null
        }
        try {
            if (!keepOutside(fd)) return null
            val seq = sequence.incrementAndGet()
            val request = byteArrayOf(if (v6) 128.toByte() else 8, 0, 0, 0, 0, 0, (seq ushr 8).toByte(), seq.toByte()) + ByteArray(24)
            val reply: Byte = if (v6) 129.toByte() else 0
            val buffer = ByteArray(256)
            val start = System.nanoTime()
            Os.sendto(fd, request, 0, request.size, 0, address, 0)
            val deadline = start + SAMPLE_TIMEOUT_MS * 1_000_000L
            var left = SAMPLE_TIMEOUT_MS
            while (left > 0) {
                val poll = StructPollfd().apply {
                    this.fd = fd
                    events = OsConstants.POLLIN.toShort()
                }
                if (Os.poll(arrayOf(poll), left) == 0) break
                val n = Os.recvfrom(fd, buffer, 0, buffer.size, 0, null)
                if (n >= 8 && buffer[0] == reply && buffer[6] == request[6] && buffer[7] == request[7]) return (System.nanoTime() - start).nanoseconds
                left = ((deadline - System.nanoTime()) / 1_000_000L).toInt()
            }
            return null
        } catch (_: Exception) {
            return null
        } finally {
            close(fd)
        }
    }

    private fun close(fd: FileDescriptor) {
        try {
            Os.close(fd)
        } catch (_: ErrnoException) {
        }
    }

    private companion object {
        const val TAG = "ServerTimer"
        const val SAMPLES = 3
        const val SAMPLE_TIMEOUT_MS = 800
        val RESOLVE_TIMEOUT = 2.seconds
        val LIMIT = 5.seconds
    }
}
