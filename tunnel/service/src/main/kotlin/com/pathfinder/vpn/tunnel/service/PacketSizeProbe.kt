package com.pathfinder.vpn.tunnel.service

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import com.pathfinder.vpn.tunnel.packet.PacketSizeSearch
import java.io.FileDescriptor
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Which IP packet sizes get through the tunnel: ICMP echoes of different sizes to a host behind
 * it, from this app (whose traffic goes through the tun, never around it). Blocking; run it off
 * the main thread.
 */
internal class PacketSizeProbe(private val target: InetAddress) {
    private val v6 = target is Inet6Address
    /** IP + ICMP headers. */
    private val headers = if (v6) 48 else 28
    private var sequence = 0

    /** Send a small request through the current VPN. The packet pipeline observes the reply. */
    fun sendEcho() {
        val fd = try {
            Os.socket(if (v6) OsConstants.AF_INET6 else OsConstants.AF_INET, OsConstants.SOCK_DGRAM, if (v6) OsConstants.IPPROTO_ICMPV6 else OsConstants.IPPROTO_ICMP)
        } catch (_: ErrnoException) {
            return
        }
        try {
            val request = byteArrayOf(if (v6) 128.toByte() else 8, 0, 0, 0, 0, 0, 0, 1)
            Os.sendto(fd, request, 0, request.size, 0, target, 0)
        } catch (_: ErrnoException) {
            // Network change or ping blocked. Only a real inbound packet can pass the check.
        } catch (_: java.net.SocketException) {
        } finally {
            try {
                Os.close(fd)
            } catch (_: ErrnoException) {
            }
        }
    }

    /** See [PacketSizeSearch.find]; null also when no ping socket can be opened. */
    fun run(top: Int): Int? {
        val fd = try {
            Os.socket(if (v6) OsConstants.AF_INET6 else OsConstants.AF_INET, OsConstants.SOCK_DGRAM, if (v6) OsConstants.IPPROTO_ICMPV6 else OsConstants.IPPROTO_ICMP)
        } catch (e: ErrnoException) {
            Log.w(TAG, "No ping socket: ${e.message}")
            return null
        }
        try {
            // Set DF and ignore the kernel's path MTU cache: each size is really sent as one packet.
            try {
                if (v6) Os.setsockoptInt(fd, IPPROTO_IPV6, IPV6_MTU_DISCOVER, PMTUDISC_PROBE) else Os.setsockoptInt(fd, IPPROTO_IP, IP_MTU_DISCOVER, PMTUDISC_PROBE)
            } catch (e: ErrnoException) {
                Log.d(TAG, "Path MTU probing not set: ${e.message}")
            }
            return PacketSizeSearch.find(top, if (v6) PacketSizeSearch.FLOOR_V6 else PacketSizeSearch.FLOOR_V4, small = headers + 56) { size, tries ->
                (1..tries).any { echo(fd, size) }
            }
        } finally {
            try {
                Os.close(fd)
            } catch (_: ErrnoException) {
            }
        }
    }

    /** One echo request of [size] bytes as an IP packet; true when its own reply comes back. */
    private fun echo(fd: FileDescriptor, size: Int): Boolean {
        val seq = ++sequence and 0xFFFF
        val request = ByteArray(size - headers + 8)
        request[0] = if (v6) 128.toByte() else 8 // echo request; the kernel fills id and checksum
        request[6] = (seq ushr 8).toByte()
        request[7] = seq.toByte()
        for (i in 8 until request.size) request[i] = i.toByte()
        val reply: Byte = if (v6) 129.toByte() else 0
        val buffer = ByteArray(request.size + 64)
        try {
            Os.sendto(fd, request, 0, request.size, 0, target, 0)
            val deadline = System.nanoTime() + WAIT_MS * 1_000_000L
            var left = WAIT_MS.toInt()
            while (left > 0) {
                val poll = StructPollfd().apply {
                    this.fd = fd
                    events = OsConstants.POLLIN.toShort()
                }
                if (Os.poll(arrayOf(poll), left) == 0) break
                val n = Os.recvfrom(fd, buffer, 0, buffer.size, 0, null)
                // A late reply to an earlier, smaller echo must not count.
                if (n == request.size && buffer[0] == reply && buffer[6] == request[6] && buffer[7] == request[7]) return true
                left = ((deadline - System.nanoTime()) / 1_000_000L).toInt()
            }
        } catch (_: ErrnoException) {
            // EMSGSIZE above the tun's MTU, unreachable while the tunnel is down...
        } catch (_: java.net.SocketException) {
        }
        return false
    }

    private companion object {
        const val TAG = "PacketSize"
        const val WAIT_MS = 1_500L
        // linux/in.h, linux/in6.h: not in OsConstants.
        const val IPPROTO_IP = 0
        const val IPPROTO_IPV6 = 41
        const val IP_MTU_DISCOVER = 10
        const val IPV6_MTU_DISCOVER = 23
        const val PMTUDISC_PROBE = 3
    }
}

/** The DNS servers in [servers] that the tun routes (and doesn't exclude): hosts to ping for the check. */
internal fun pingTargets(servers: List<String>, routes: List<String>, excluded: List<String>): List<InetAddress> =
    servers.distinct().mapNotNull(::literal).filter { address ->
        routes.any { covers(it, address) } && excluded.none { covers(it, address) }
    }

private fun literal(text: String): InetAddress? {
    val value = text.trim()
    if (value.isEmpty() || !(':' in value || value.all { it.isDigit() || it == '.' })) return null // never a lookup
    return runCatching { InetAddress.getByName(value) }.getOrNull()
}

/** [cidr] ("10.0.0.0/8", "::/0", or a bare address) contains [address]. */
private fun covers(cidr: String, address: InetAddress): Boolean {
    val network = literal(cidr.substringBefore('/'))?.address ?: return false
    val bytes = address.address
    if (network.size != bytes.size) return false
    val prefix = cidr.substringAfter('/', "").toIntOrNull() ?: (bytes.size * 8)
    for (bit in 0 until prefix.coerceIn(0, bytes.size * 8)) {
        val mask = 0x80 ushr (bit % 8)
        if ((network[bit / 8].toInt() and mask) != (bytes[bit / 8].toInt() and mask)) return false
    }
    return true
}
