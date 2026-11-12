package com.example.pathfinder_vpn.tunnel.packet

import java.io.ByteArrayOutputStream
import java.net.InetAddress

/** Hand-built packets for the tests. */
internal object TestPackets {
    fun ip4(src: String, dst: String, proto: Int, l4: ByteArray): ByteArray {
        val p = ByteArray(20 + l4.size)
        p[0] = 0x45
        PacketBuilder.put16(p, 2, p.size)
        p[8] = 64
        p[9] = proto.toByte()
        InetAddress.getByName(src).address.copyInto(p, 12)
        InetAddress.getByName(dst).address.copyInto(p, 16)
        PacketBuilder.put16(p, 10, PacketBuilder.fold(PacketBuilder.add(0, p, 0, 20)))
        l4.copyInto(p, 20)
        return p
    }

    fun ip6(src: String, dst: String, proto: Int, l4: ByteArray): ByteArray {
        val p = ByteArray(40 + l4.size)
        p[0] = 0x60
        PacketBuilder.put16(p, 4, l4.size)
        p[6] = proto.toByte()
        p[7] = 64
        InetAddress.getByName(src).address.copyInto(p, 8)
        InetAddress.getByName(dst).address.copyInto(p, 24)
        l4.copyInto(p, 40)
        return p
    }

    fun udp(srcPort: Int, dstPort: Int, payload: ByteArray): ByteArray {
        val u = ByteArray(8 + payload.size)
        PacketBuilder.put16(u, 0, srcPort)
        PacketBuilder.put16(u, 2, dstPort)
        PacketBuilder.put16(u, 4, u.size)
        payload.copyInto(u, 8)
        return u
    }

    fun tcp(srcPort: Int, dstPort: Int, flags: Int, seq: Int = 1000, ack: Int = 0, payload: Int = 0): ByteArray {
        val t = ByteArray(20 + payload)
        PacketBuilder.put16(t, 0, srcPort)
        PacketBuilder.put16(t, 2, dstPort)
        PacketBuilder.put16(t, 4, seq ushr 16); PacketBuilder.put16(t, 6, seq)
        PacketBuilder.put16(t, 8, ack ushr 16); PacketBuilder.put16(t, 10, ack)
        t[12] = 0x50
        t[13] = flags.toByte()
        PacketBuilder.put16(t, 14, 65535)
        return t
    }

    fun icmpEcho(request: Boolean) = byteArrayOf(if (request) 8 else 0, 0, 0, 0, 0, 1, 0, 1)

    fun dnsQuery(id: Int, name: String, type: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf((id ushr 8).toByte(), id.toByte(), 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0))
        out.write(encodeName(name))
        out.write(byteArrayOf(0, type.toByte(), 0, 1))
        return out.toByteArray()
    }

    /** A response: question, then a CNAME to [cname] if given, then an A record for [address]. */
    fun dnsResponse(id: Int, name: String, address: String, cname: String? = null, ttl: Int = 600): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf((id ushr 8).toByte(), id.toByte(), 0x81.toByte(), 0x80.toByte(), 0, 1, 0, (if (cname != null) 2 else 1).toByte(), 0, 0, 0, 0))
        out.write(encodeName(name))
        out.write(byteArrayOf(0, 1, 0, 1))
        fun record(type: Int, data: ByteArray, owner: ByteArray) {
            out.write(owner)
            out.write(byteArrayOf(0, type.toByte(), 0, 1, (ttl ushr 24).toByte(), (ttl ushr 16).toByte(), (ttl ushr 8).toByte(), ttl.toByte()))
            out.write(byteArrayOf((data.size ushr 8).toByte(), data.size.toByte()))
            out.write(data)
        }
        if (cname != null) {
            record(5, encodeName(cname), byteArrayOf(0xC0.toByte(), 12))
            record(1, InetAddress.getByName(address).address, encodeName(cname))
        } else {
            record(1, InetAddress.getByName(address).address, byteArrayOf(0xC0.toByte(), 12))
        }
        return out.toByteArray()
    }

    private fun encodeName(name: String): ByteArray {
        val out = ByteArrayOutputStream()
        name.split('.').forEach { label -> out.write(label.length); out.write(label.toByteArray()) }
        out.write(0)
        return out.toByteArray()
    }
}
