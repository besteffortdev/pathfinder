package com.pathfinder.vpn.tunnel.packet

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import java.io.FileDescriptor
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Sits between the tun and the engine (design 7.4): the engine gets one end of a datagram
 * socketpair instead of the tun, and two threads move packets through [filter]:
 * tun -> filter -> engine for what apps send, engine -> filter -> tun for what comes back.
 *
 * The tun stays owned by the caller; [stop] ends the threads and closes our end of the pair.
 */
class PacketPipeline(
    private val tun: ParcelFileDescriptor,
    val filter: PacketFilter,
    private val doh: DohClient?,
) {
    private val ours = FileDescriptor()
    private val theirs = FileDescriptor()
    private val wake: Array<FileDescriptor> = Os.pipe()
    @Volatile private var running = true
    private val threads = mutableListOf<Thread>()
    private val malformed = AtomicInteger()

    // Per pipeline (hence per tun). Local DNS replies and WebSocket control frames never count.
    @Volatile private var sent = false
    @Volatile var returnedTraffic = false
        private set
    private val resolver: ExecutorService? = doh?.let {
        ThreadPoolExecutor(1, DOH_THREADS, 30, TimeUnit.SECONDS, LinkedBlockingQueue(DOH_QUEUE), ThreadPoolExecutor.DiscardPolicy())
    }

    /**
     * The largest IP packet that gets through the tunnel, from the packet size check; 0 = no
     * limit. TCP SYNs in both directions get an MSS that fits (MssClamp).
     */
    @Volatile var mtuLimit = 0

    /** What the engine reads and writes instead of the tun. The caller hands it over; the engine closes it. */
    val engineEnd: ParcelFileDescriptor

    init {
        Os.socketpair(OsConstants.AF_UNIX, OsConstants.SOCK_DGRAM, 0, ours, theirs)
        for (fd in listOf(ours, theirs)) {
            Os.setsockoptInt(fd, OsConstants.SOL_SOCKET, OsConstants.SO_SNDBUF, SOCKET_BUFFER)
            Os.setsockoptInt(fd, OsConstants.SOL_SOCKET, OsConstants.SO_RCVBUF, SOCKET_BUFFER)
        }
        // A slow engine must not stall the tun: when its queue is full we drop, like a router.
        Os.fcntlInt(ours, OsConstants.F_SETFL, Os.fcntlInt(ours, OsConstants.F_GETFL, 0) or OsConstants.O_NONBLOCK)
        engineEnd = ParcelFileDescriptor.dup(theirs)
        Os.close(theirs)
    }

    fun start() {
        threads += Thread({ pump(tun.fileDescriptor, outbound = true) }, "packet-out")
        threads += Thread({ pump(ours, outbound = false) }, "packet-in")
        threads.forEach { it.priority = Thread.MAX_PRIORITY; it.start() }
    }

    fun stop() {
        if (!running) return
        running = false
        try {
            Os.write(wake[1], byteArrayOf(1), 0, 1)
        } catch (_: ErrnoException) {
        }
        threads.forEach { it.join(STOP_TIMEOUT_MS) }
        resolver?.shutdownNow()
        listOf(ours, wake[0], wake[1]).forEach { runCatching { Os.close(it) } }
        Log.i(TAG, "Stopped: ${filter.dropped} packets dropped, ${filter.blockedQueries} DNS queries blocked")
    }

    private fun pump(from: FileDescriptor, outbound: Boolean) {
        val buf = ByteArray(MAX_PACKET)
        val polls = arrayOf(
            StructPollfd().apply { fd = from; events = OsConstants.POLLIN.toShort() },
            StructPollfd().apply { fd = wake[0]; events = OsConstants.POLLIN.toShort() },
        )
        try {
            while (running) {
                polls.forEach { it.revents = 0 }
                try {
                    Os.poll(polls, -1)
                } catch (e: ErrnoException) {
                    if (e.errno == OsConstants.EINTR) continue else throw e
                }
                if (!running || polls[1].revents.toInt() != 0) break
                val events = polls[0].revents.toInt()
                if (events and (OsConstants.POLLERR or OsConstants.POLLNVAL) != 0) break
                if (events and OsConstants.POLLIN == 0) {
                    if (events and OsConstants.POLLHUP != 0) break
                    continue
                }
                val n = try {
                    Os.read(from, buf, 0, buf.size)
                } catch (e: ErrnoException) {
                    if (e.errno == OsConstants.EAGAIN || e.errno == OsConstants.EINTR) continue else throw e
                }
                if (n <= 0) {
                    if (events and OsConstants.POLLHUP != 0) break
                    continue
                }
                try {
                    handle(buf, n, outbound)
                } catch (e: RuntimeException) {
                    // A packet the filter can't handle is dropped; it must not end this direction's loop.
                    if (malformed.incrementAndGet() <= 5) Log.w(TAG, "Dropped a packet the filter could not handle", e)
                }
            }
        } catch (e: Exception) {
            if (running) Log.w(TAG, "${if (outbound) "Outbound" else "Inbound"} packet loop ended", e)
        }
    }

    private fun handle(buf: ByteArray, n: Int, outbound: Boolean) {
        when (val verdict = if (outbound) filter.outbound(buf, n) else filter.inbound(buf, n)) {
            Verdict.Forward -> {
                val limit = mtuLimit
                if (limit > 0) MssClamp.clamp(buf, n, limit)
                if (outbound) {
                    if (send(ours, buf, n) && !sent) sent = true
                } else {
                    if (send(tun.fileDescriptor, buf, n) && sent && !returnedTraffic) returnedTraffic = true
                }
            }
            Verdict.Drop -> Unit
            is Verdict.Reply -> send(tun.fileDescriptor, verdict.packet, verdict.packet.size)
            is Verdict.Resolve -> resolver?.execute { resolve(verdict.packet, verdict.length) }
        }
    }

    private fun resolve(packet: ByteArray, length: Int) {
        val view = PacketView()
        if (!view.parse(packet, length)) return
        val at = view.udpPayload
        val q = Dns.question(packet, at, view.udpPayloadLength) ?: return
        val answer = doh?.query(packet, at, view.udpPayloadLength)
            ?.takeIf { it.size >= 12 }
            ?.also { filter.remember(it, 0, it.size) }
            ?: Dns.errorAnswer(packet, at, q, Dns.RCODE_SERVFAIL)
        if (running) send(tun.fileDescriptor, PacketBuilder.udpReply(view, answer), -1)
    }

    /** Never blocks the loop: a full engine queue or a closed engine end drops the packet. */
    private fun send(to: FileDescriptor, data: ByteArray, length: Int): Boolean {
        val size = if (length < 0) data.size else length
        return try {
            Os.write(to, data, 0, size) == size
        } catch (_: ErrnoException) {
            // EAGAIN (queue full), ECONNREFUSED (engine gone), EIO (tun closing)
            false
        }
    }

    private companion object {
        const val TAG = "PacketPipeline"
        const val MAX_PACKET = 65_535
        const val SOCKET_BUFFER = 1 shl 20
        const val DOH_THREADS = 4
        const val DOH_QUEUE = 256
        const val STOP_TIMEOUT_MS = 2_000L
    }
}
