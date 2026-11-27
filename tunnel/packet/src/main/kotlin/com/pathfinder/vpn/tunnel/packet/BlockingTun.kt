/*
 * The kill switch's tun reader (design 7.1). The app stays inside the VPN like every other app, so
 * Android updates the VPN in place when the real tunnel replaces this one instead of tearing it down
 * and rebuilding it (a window where Android has been seen to leak DNS). The engines still need to
 * look up their servers: the gate picks out this app's queries to the sink resolver and the
 * upstream answers them from the underlying network. Everything else is dropped.
 *
 * The tun stays owned by the caller; stop() ends the thread.
 */
package com.pathfinder.vpn.tunnel.packet

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Which packets on the kill switch's tun get an answer: DNS queries to a sink address that this
 * app sent (the engines looking up their servers). Everything else stays blocked.
 */
class SinkDnsGate(
    sinks: List<ByteArray>,
    private val ownUid: Int,
    private val uids: UidResolver,
) {
    enum class Result { ANSWER, DROP, ASK_AGAIN }

    private val sinks = sinks.toList()

    /** A DNS query to a sink, whoever sent it. Cheap: no lookup. */
    internal fun isSinkQuery(p: PacketView): Boolean {
        if (p.protocol != Proto.UDP || p.l4 < 0 || p.dstPort != 53 || p.udpPayload < 0) return false
        val dst = p.dstAddress()
        if (sinks.none { it.contentEquals(dst) }) return false
        return Dns.question(p.buf, p.udpPayload, p.udpPayloadLength) != null
    }

    /** Who sent [p], or -1; for logs. */
    internal fun owner(p: PacketView): Int = try {
        uids.uid(Proto.UDP, p.srcAddress(), p.srcPort, p.dstAddress(), p.dstPort)
    } catch (_: RuntimeException) {
        -1
    }

    internal fun check(p: PacketView): Result {
        if (!isSinkQuery(p)) return Result.DROP
        val owner = try {
            uids.uid(Proto.UDP, p.srcAddress(), p.srcPort, p.dstAddress(), p.dstPort)
        } catch (_: RuntimeException) {
            -1
        }
        return when (owner) {
            ownUid -> Result.ANSWER
            -1 -> Result.ASK_AGAIN // "too early": the lookup may know the socket in a moment
            else -> Result.DROP
        }
    }
}

/** Reads the kill switch's tun: answers only this app's sink-DNS lookups and drops the rest (see the file header). */
class BlockingTun(
    private val tun: ParcelFileDescriptor,
    private val gate: SinkDnsGate,
    /** Sends a raw DNS query outside the VPN; calls back with the answer, or null. */
    private val upstream: (query: ByteArray, answer: (ByteArray?) -> Unit) -> Unit,
) {
    private val wake: Array<java.io.FileDescriptor> = Os.pipe()
    @Volatile private var running = true
    private var thread: Thread? = null
    private val workers: ExecutorService =
        ThreadPoolExecutor(1, WORKERS, 30, TimeUnit.SECONDS, LinkedBlockingQueue(QUEUE), ThreadPoolExecutor.DiscardPolicy())
    private val answered = AtomicLong()
    private val dropped = AtomicLong()
    private val described = java.util.concurrent.atomic.AtomicInteger()

    fun start() {
        thread = Thread(::pump, "blocking-tun").also { it.start() }
    }

    fun stop() {
        if (!running) return
        running = false
        try {
            Os.write(wake[1], byteArrayOf(1), 0, 1)
        } catch (_: ErrnoException) {
        }
        thread?.join(STOP_TIMEOUT_MS)
        workers.shutdownNow()
        wake.forEach { runCatching { Os.close(it) } }
        Log.i(TAG, "Stopped: ${answered.get()} lookups for the engines answered, ${dropped.get()} packets dropped")
    }

    private fun pump() {
        val buf = ByteArray(MAX_PACKET)
        val view = PacketView()
        val polls = arrayOf(
            StructPollfd().apply { fd = tun.fileDescriptor; events = OsConstants.POLLIN.toShort() },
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
                if (events and (OsConstants.POLLERR or OsConstants.POLLNVAL or OsConstants.POLLHUP) != 0) break
                if (events and OsConstants.POLLIN == 0) continue
                val n = try {
                    Os.read(tun.fileDescriptor, buf, 0, buf.size)
                } catch (e: ErrnoException) {
                    if (e.errno == OsConstants.EAGAIN || e.errno == OsConstants.EINTR) continue else throw e
                }
                if (n <= 0 || !view.parse(buf, n)) continue
                if (gate.isSinkQuery(view)) {
                    // Who sent it is a binder call: off this thread, as are its retries.
                    val packet = buf.copyOf(n)
                    workers.execute { answer(packet) }
                } else {
                    describe(view, "not a lookup for the sink")
                    dropped.incrementAndGet()
                }
            }
        } catch (e: Exception) {
            if (running) Log.w(TAG, "Packet loop ended", e)
        }
    }

    private fun answer(packet: ByteArray) {
        val view = PacketView()
        if (!view.parse(packet, packet.size)) return
        var result = gate.check(view)
        var tries = 1
        while (result == SinkDnsGate.Result.ASK_AGAIN && tries < OWNER_TRIES && running) {
            try {
                Thread.sleep(OWNER_RETRY_MS)
            } catch (_: InterruptedException) {
                return // stopping
            }
            result = gate.check(view)
            tries++
        }
        if (result != SinkDnsGate.Result.ANSWER) {
            describe(view, if (result == SinkDnsGate.Result.ASK_AGAIN) "owner unknown after $tries tries" else "owner uid ${gate.owner(view)}")
            dropped.incrementAndGet()
            return
        }
        val at = view.udpPayload
        val q = Dns.question(packet, at, view.udpPayloadLength) ?: return
        upstream(packet.copyOfRange(at, at + view.udpPayloadLength)) { reply ->
            val payload = reply?.takeIf { it.size >= 12 } ?: Dns.errorAnswer(packet, at, q, Dns.RCODE_SERVFAIL)
            if (reply != null) answered.incrementAndGet()
            if (running) {
                try {
                    val out = PacketBuilder.udpReply(view, payload)
                    Os.write(tun.fileDescriptor, out, 0, out.size)
                } catch (_: ErrnoException) {
                    // the tun is closing
                }
            }
        }
    }

    /** The first few drops, for diagnosis: what was sent where. */
    private fun describe(p: PacketView, why: String) {
        if (described.incrementAndGet() > MAX_DESCRIBED) return
        val proto = when (p.protocol) { Proto.UDP -> "UDP"; Proto.TCP -> "TCP"; else -> "protocol ${p.protocol}" }
        fun at(a: ByteArray, port: Int) = runCatching { java.net.InetAddress.getByAddress(a).hostAddress }.getOrDefault("?") + ":" + port
        Log.i(TAG, "Dropped $proto ${at(p.srcAddress(), p.srcPort)} -> ${at(p.dstAddress(), p.dstPort)}: $why")
    }

    private companion object {
        const val TAG = "BlockingTun"
        const val MAX_PACKET = 65_535
        const val WORKERS = 4
        const val QUEUE = 64
        const val OWNER_TRIES = 4
        const val OWNER_RETRY_MS = 25L
        const val MAX_DESCRIBED = 8
        const val STOP_TIMEOUT_MS = 2_000L
    }
}
