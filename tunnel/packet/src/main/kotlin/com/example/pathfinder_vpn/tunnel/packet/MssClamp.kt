package com.example.pathfinder_vpn.tunnel.packet

/**
 * Lowers the MSS option of TCP SYN and SYN-ACK packets, so that neither end of a connection
 * sends segments bigger than an IP packet of [mtu] bytes can hold. That fixes networks that lose
 * large packets without an ICMP "too big" (a black hole), which the packet size check finds.
 *
 * Works in place on one IP packet and fixes the TCP checksum. Only TCP right after the IP header
 * (no IPv6 extension headers, no fragments); a SYN without an MSS option already means 536
 * (IPv4) or 1220 (IPv6), below any limit used here.
 */
internal object MssClamp {
    private const val SYN = 0x02
    private const val OPTION_END = 0
    private const val OPTION_NOP = 1
    private const val OPTION_MSS = 2

    /** The MSS for packets of [mtu] bytes: minus the IP and TCP headers. */
    fun mss(mtu: Int, version: Int): Int = mtu - if (version == 6) 60 else 40

    /** True when [buf] was a SYN with a larger MSS and now has [mss] for [mtu]. */
    fun clamp(buf: ByteArray, length: Int, mtu: Int): Boolean {
        if (length < 20 || length > buf.size) return false
        val version = (buf[0].toInt() and 0xFF) ushr 4
        val ipLength: Int
        val tcpLength: Int
        when (version) {
            4 -> {
                ipLength = (buf[0].toInt() and 0x0F) * 4
                if (ipLength < 20 || buf[9].toInt() != Proto.TCP) return false
                if (u16(buf, 6) and 0x3FFF != 0) return false // a fragment
                tcpLength = minOf(u16(buf, 2), length) - ipLength
            }
            6 -> {
                ipLength = 40
                if (length < 40 || buf[6].toInt() != Proto.TCP) return false
                tcpLength = minOf(u16(buf, 4), length - 40)
            }
            else -> return false
        }
        val limit = mss(mtu, version)
        if (tcpLength < 20 || limit <= 0) return false
        val t = ipLength
        if (buf[t + 13].toInt() and SYN == 0) return false
        val dataOffset = ((buf[t + 12].toInt() and 0xF0) ushr 4) * 4
        if (dataOffset < 20 || dataOffset > tcpLength) return false
        var i = t + 20
        val end = t + dataOffset
        while (i < end) {
            when (val kind = buf[i].toInt() and 0xFF) {
                OPTION_END -> return false
                OPTION_NOP -> i++
                else -> {
                    if (i + 1 >= end) return false
                    val size = buf[i + 1].toInt() and 0xFF
                    if (size < 2 || i + size > end) return false
                    if (kind == OPTION_MSS && size == 4) {
                        if (u16(buf, i + 2) <= limit) return false
                        PacketBuilder.put16(buf, i + 2, limit)
                        checksum(buf, version, t, tcpLength)
                        return true
                    }
                    i += size
                }
            }
        }
        return false
    }

    private fun checksum(buf: ByteArray, version: Int, t: Int, tcpLength: Int) {
        PacketBuilder.put16(buf, t + 16, 0)
        var sum = if (version == 4) {
            PacketBuilder.add(0, buf, 12, 8) + Proto.TCP + tcpLength
        } else {
            PacketBuilder.add(0, buf, 8, 32) + tcpLength + Proto.TCP
        }
        sum = PacketBuilder.add(sum, buf, t, tcpLength)
        PacketBuilder.put16(buf, t + 16, PacketBuilder.fold(sum))
    }

    private fun u16(b: ByteArray, at: Int) = ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)
}
