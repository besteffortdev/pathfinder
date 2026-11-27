package com.pathfinder.vpn.tunnel.packet

/** IP protocol numbers. */
internal object Proto {
    const val ICMP = 1
    const val TCP = 6
    const val UDP = 17
    const val ICMPV6 = 58
}

/** One IP packet parsed in place (no copy, reused per thread): addresses, protocol, ports, TCP flags. */
internal class PacketView {
    var buf: ByteArray = EMPTY; private set
    var length = 0; private set
    var version = 0; private set
    var protocol = -1; private set
    /** Start of the TCP/UDP/ICMP header, or -1 (not a first fragment, or truncated). */
    var l4 = -1; private set
    var srcPort = 0; private set
    var dstPort = 0; private set
    var tcpFlags = 0; private set
    private var srcAt = 0
    private var dstAt = 0

    val addressLength get() = if (version == 4) 4 else 16
    val hasPorts get() = l4 >= 0 && (protocol == Proto.TCP || protocol == Proto.UDP)

    /** False for anything that is not a well-formed IPv4 or IPv6 packet. */
    fun parse(buf: ByteArray, length: Int): Boolean {
        this.buf = buf
        this.length = length
        protocol = -1; l4 = -1; srcPort = 0; dstPort = 0; tcpFlags = 0
        if (length < 1) return false
        version = (buf[0].toInt() ushr 4) and 0xF
        when (version) {
            4 -> {
                if (length < 20) return false
                val ihl = (buf[0].toInt() and 0xF) * 4
                if (ihl < 20 || ihl > length) return false
                protocol = buf[9].toInt() and 0xFF
                srcAt = 12; dstAt = 16
                val fragmentOffset = u16(6) and 0x1FFF
                if (fragmentOffset == 0) l4 = ihl
            }
            6 -> {
                if (length < 40) return false
                srcAt = 8; dstAt = 24
                var next = buf[6].toInt() and 0xFF
                var at = 40
                // Walk the extension headers we may meet; anything else is the payload.
                while (true) {
                    when (next) {
                        0, 43, 60 -> {
                            if (at + 8 > length) return true.also { protocol = next }
                            val size = ((buf[at + 1].toInt() and 0xFF) + 1) * 8
                            next = buf[at].toInt() and 0xFF
                            at += size
                        }
                        44 -> {
                            if (at + 8 > length) return true.also { protocol = next }
                            val offset = u16(at + 2) and 0xFFF8
                            next = buf[at].toInt() and 0xFF
                            at += 8
                            if (offset != 0) { protocol = next; return true }
                        }
                        else -> break
                    }
                }
                protocol = next
                if (at <= length) l4 = at
            }
            else -> return false
        }
        if (l4 >= 0) {
            when (protocol) {
                Proto.TCP -> if (l4 + 20 <= length) {
                    srcPort = u16(l4); dstPort = u16(l4 + 2); tcpFlags = buf[l4 + 13].toInt() and 0x3F
                } else l4 = -1
                Proto.UDP -> if (l4 + 8 <= length) {
                    srcPort = u16(l4); dstPort = u16(l4 + 2)
                } else l4 = -1
                // Type, code and checksum at least: the filter reads the type.
                Proto.ICMP, Proto.ICMPV6 -> if (l4 + 4 > length) l4 = -1
            }
        }
        return true
    }

    fun srcAddress(): ByteArray = buf.copyOfRange(srcAt, srcAt + addressLength)
    fun dstAddress(): ByteArray = buf.copyOfRange(dstAt, dstAt + addressLength)

    /** The address as two longs, IPv4 mapped into IPv6, for hashing without allocating arrays. */
    fun addressHi(source: Boolean): Long = if (version == 4) 0L else long(if (source) srcAt else dstAt)
    fun addressLo(source: Boolean): Long {
        val at = if (source) srcAt else dstAt
        return if (version == 4) (0xFFFFL shl 32) or (u32(at).toLong() and 0xFFFFFFFFL) else long(at + 8)
    }

    /** UDP payload start and size, or -1. */
    val udpPayload get() = if (protocol == Proto.UDP && l4 >= 0) l4 + 8 else -1
    val udpPayloadLength get() = if (udpPayload < 0) 0 else minOf(length, l4 + u16(l4 + 4)) - udpPayload

    fun u16(at: Int) = ((buf[at].toInt() and 0xFF) shl 8) or (buf[at + 1].toInt() and 0xFF)
    fun u32(at: Int) = (u16(at) shl 16) or u16(at + 2)
    private fun long(at: Int) = (u32(at).toLong() shl 32) or (u32(at + 4).toLong() and 0xFFFFFFFFL)

    companion object {
        private val EMPTY = ByteArray(0)
        const val TCP_FIN = 0x01
        const val TCP_SYN = 0x02
        const val TCP_RST = 0x04
        const val TCP_ACK = 0x10
    }
}

/** Packets the filter writes back to the tun itself: DNS answers and TCP resets. */
internal object PacketBuilder {
    /** A UDP packet from the request's destination back to its source, carrying [payload]. */
    fun udpReply(request: PacketView, payload: ByteArray, payloadLength: Int = payload.size): ByteArray {
        val ipLength = if (request.version == 4) 20 else 40
        val packet = ByteArray(ipLength + 8 + payloadLength)
        ipHeader(request, packet, Proto.UDP, 8 + payloadLength)
        val u = ipLength
        put16(packet, u, request.dstPort)
        put16(packet, u + 2, request.srcPort)
        put16(packet, u + 4, 8 + payloadLength)
        payload.copyInto(packet, u + 8, 0, payloadLength)
        var sum = pseudoHeader(packet, request.version, Proto.UDP, 8 + payloadLength)
        sum = add(sum, packet, u, 8 + payloadLength)
        val check = fold(sum).let { if (it == 0) 0xFFFF else it }
        put16(packet, u + 6, check)
        return packet
    }

    /** RST for a TCP segment, as the remote end would send it (RFC 9293 3.10.7.1). */
    fun tcpReset(request: PacketView): ByteArray {
        val ipLength = if (request.version == 4) 20 else 40
        val packet = ByteArray(ipLength + 20)
        ipHeader(request, packet, Proto.TCP, 20)
        val t = ipLength
        val r = request.l4
        put16(packet, t, request.dstPort)
        put16(packet, t + 2, request.srcPort)
        val dataOffset = ((request.buf[r + 12].toInt() and 0xF0) ushr 4) * 4
        val payload = (request.length - r - dataOffset).coerceAtLeast(0)
        if (request.tcpFlags and PacketView.TCP_ACK != 0) {
            putInt(packet, t + 4, request.u32(r + 8))
            packet[t + 13] = PacketView.TCP_RST.toByte()
        } else {
            var ack = request.u32(r + 4) + payload
            if (request.tcpFlags and PacketView.TCP_SYN != 0) ack++
            if (request.tcpFlags and PacketView.TCP_FIN != 0) ack++
            putInt(packet, t + 8, ack)
            packet[t + 13] = (PacketView.TCP_RST or PacketView.TCP_ACK).toByte()
        }
        packet[t + 12] = 0x50
        var sum = pseudoHeader(packet, request.version, Proto.TCP, 20)
        sum = add(sum, packet, t, 20)
        put16(packet, t + 16, fold(sum))
        return packet
    }

    private fun ipHeader(request: PacketView, packet: ByteArray, protocol: Int, l4Length: Int) {
        val src = request.dstAddress()
        val dst = request.srcAddress()
        if (request.version == 4) {
            packet[0] = 0x45
            put16(packet, 2, 20 + l4Length)
            put16(packet, 6, 0x4000) // don't fragment
            packet[8] = 64
            packet[9] = protocol.toByte()
            src.copyInto(packet, 12)
            dst.copyInto(packet, 16)
            put16(packet, 10, fold(add(0, packet, 0, 20)))
        } else {
            packet[0] = 0x60
            put16(packet, 4, l4Length)
            packet[6] = protocol.toByte()
            packet[7] = 64
            src.copyInto(packet, 8)
            dst.copyInto(packet, 24)
        }
    }

    private fun pseudoHeader(packet: ByteArray, version: Int, protocol: Int, l4Length: Int): Long =
        if (version == 4) add(0, packet, 12, 8) + protocol + l4Length else add(0, packet, 8, 32) + l4Length + protocol

    /** Ones' complement sum of 16-bit words (an odd last byte is padded with zero). */
    fun add(start: Long, b: ByteArray, offset: Int, length: Int): Long {
        var sum = start
        var i = offset
        val end = offset + length
        while (i + 1 < end) {
            sum += ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < end) sum += (b[i].toInt() and 0xFF) shl 8
        return sum
    }

    fun fold(start: Long): Int {
        var sum = start
        while (sum ushr 16 != 0L) sum = (sum and 0xFFFF) + (sum ushr 16)
        return sum.toInt().inv() and 0xFFFF
    }

    fun put16(b: ByteArray, at: Int, value: Int) {
        b[at] = (value ushr 8).toByte()
        b[at + 1] = value.toByte()
    }

    private fun putInt(b: ByteArray, at: Int, value: Int) {
        put16(b, at, value ushr 16)
        put16(b, at + 2, value)
    }
}
