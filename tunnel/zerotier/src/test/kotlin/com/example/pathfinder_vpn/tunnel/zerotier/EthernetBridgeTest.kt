package com.example.pathfinder_vpn.tunnel.zerotier

import com.example.pathfinder_vpn.tunnel.zerotier.EthernetBridge.Companion.BROADCAST
import com.example.pathfinder_vpn.tunnel.zerotier.EthernetBridge.Companion.ETHERTYPE_ARP
import com.example.pathfinder_vpn.tunnel.zerotier.EthernetBridge.Companion.ETHERTYPE_IPV4
import com.example.pathfinder_vpn.tunnel.zerotier.EthernetBridge.Companion.ETHERTYPE_IPV6
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EthernetBridgeTest {
    private val nwid = 0x8056c2e21c000001uL.toLong()
    private val myMac = 0x021111111111L
    private val peerMac = 0x022222222222L

    private class Sent(val dest: Long, val etherType: Int, val data: ByteArray)

    private val sent = mutableListOf<Sent>()
    private val delivered = mutableListOf<ByteArray>()
    private var now = 1_000_000L
    private val bridge = EthernetBridge(
        nwid,
        network = { dest, type, frame, length -> sent += Sent(dest, type, frame.copyOf(length)) },
        tun = { p, o, l -> delivered += p.copyOfRange(o, o + l) },
        clock = { now },
    )

    private fun ip(text: String) = IpPrefix.literal(text)!!
    private fun prefix(text: String) = IpPrefix.parse(text)!!

    private fun ipv4(dest: String, source: String = "10.0.0.1"): ByteArray = ByteArray(28).also {
        it[0] = 0x45
        it[9] = 17
        ip(source).copyInto(it, 12)
        ip(dest).copyInto(it, 16)
    }

    private fun ipv6(dest: String, source: String, next: Int = 17, payload: ByteArray = ByteArray(8)): ByteArray =
        ByteArray(40 + payload.size).also {
            it[0] = 0x60
            it[4] = (payload.size shr 8).toByte(); it[5] = payload.size.toByte()
            it[6] = next.toByte()
            it[7] = 64
            ip(source).copyInto(it, 8)
            ip(dest).copyInto(it, 24)
            payload.copyInto(it, 40)
        }

    private fun arp(op: Int, senderMac: Long, senderIp: String, targetIp: String) = ByteArray(28).also {
        it[1] = 1; it[2] = 0x08; it[4] = 6; it[5] = 4; it[7] = op.toByte()
        for (i in 0 until 6) it[8 + i] = (senderMac ushr (40 - 8 * i)).toByte()
        ip(senderIp).copyInto(it, 14)
        ip(targetIp).copyInto(it, 24)
    }

    private fun v4() = bridge.configure(
        EthernetBridge.Interface(
            myMac, listOf(prefix("10.0.0.1/24")),
            listOf(NetworkConfig.Route(prefix("192.168.50.0/24"), ip("10.0.0.254"), 0)),
        ),
    )

    @Test
    fun `member MACs follow ZeroTier's rule`() {
        assertEquals(0x021a2b20af9cL, EthernetBridge.macFor(0x1a2b3c4d5eL, nwid))
    }

    @Test
    fun `an unknown neighbor is asked with ARP, and the held packet goes once it answers`() {
        v4()
        val packet = ipv4("10.0.0.2")
        bridge.fromTun(packet, packet.size)
        val ask = sent.single()
        assertEquals(BROADCAST, ask.dest)
        assertEquals(ETHERTYPE_ARP, ask.etherType)
        assertArrayEquals(ip("10.0.0.2"), ask.data.copyOfRange(24, 28))
        sent.clear()

        bridge.fromNetwork(peerMac, myMac, ETHERTYPE_ARP, arp(2, peerMac, "10.0.0.2", "10.0.0.1"))
        assertEquals(peerMac, sent.single().dest)
        assertArrayEquals(packet, sent.single().data)
        sent.clear()

        bridge.fromTun(packet, packet.size)
        assertEquals(listOf(peerMac), sent.map { it.dest })
    }

    @Test
    fun `a request for our address is answered`() {
        v4()
        bridge.fromNetwork(peerMac, BROADCAST, ETHERTYPE_ARP, arp(1, peerMac, "10.0.0.2", "10.0.0.1"))
        val reply = sent.single()
        assertEquals(peerMac, reply.dest)
        assertEquals(2, reply.data[7].toInt())
        assertEquals(myMac, (0 until 6).fold(0L) { m, i -> (m shl 8) or (reply.data[8 + i].toLong() and 0xff) })
        assertTrue(delivered.isEmpty(), "ARP never reaches the tun")
    }

    @Test
    fun `off-subnet traffic goes to the route's gateway, and nowhere without a route`() {
        v4()
        bridge.fromTun(ipv4("192.168.50.9"), 28)
        assertArrayEquals(ip("10.0.0.254"), sent.single().data.copyOfRange(24, 28))
        sent.clear()
        bridge.fromTun(ipv4("8.8.8.8"), 28)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `asks are rate limited and held packets expire`() {
        v4()
        bridge.fromTun(ipv4("10.0.0.3"), 28)
        bridge.fromTun(ipv4("10.0.0.3"), 28)
        assertEquals(1, sent.size)
        now += EthernetBridge.HOLD_MS + 1
        bridge.fromTun(ipv4("10.0.0.3"), 28)
        assertEquals(2, sent.size)
        sent.clear()
        bridge.fromNetwork(peerMac, myMac, ETHERTYPE_ARP, arp(2, peerMac, "10.0.0.3", "10.0.0.1"))
        assertEquals(1, sent.size, "only the packet sent after the old ones expired")
    }

    @Test
    fun `broadcast and multicast need no lookup`() {
        v4()
        bridge.fromTun(ipv4("10.0.0.255"), 28)
        bridge.fromTun(ipv4("255.255.255.255"), 28)
        bridge.fromTun(ipv4("224.0.0.251"), 28)
        assertEquals(listOf(BROADCAST, BROADCAST, 0x01005e0000fbL), sent.map { it.dest })
    }

    @Test
    fun `our own MAC is never learned`() {
        v4()
        bridge.fromNetwork(peerMac, myMac, ETHERTYPE_ARP, arp(2, myMac, "10.0.0.2", "10.0.0.1"))
        bridge.fromTun(ipv4("10.0.0.2"), 28)
        assertEquals(ETHERTYPE_ARP, sent.single().etherType)
    }

    @Test
    fun `IP packets from the network reach the tun, and teach the sender's MAC`() {
        v4()
        val packet = ipv4("10.0.0.1", source = "10.0.0.7")
        bridge.fromNetwork(peerMac, myMac, ETHERTYPE_IPV4, packet)
        assertArrayEquals(packet, delivered.single())
        bridge.fromTun(ipv4("10.0.0.7"), 28)
        assertEquals(peerMac, sent.single().dest)
    }

    @Test
    fun `RFC4193 peers are reached without neighbor discovery`() {
        // fd + network id + 9993 + ZeroTier address.
        val mine = "fd80:56c2:e21c:0000:0199:9311:1111:1111"
        bridge.configure(EthernetBridge.Interface(myMac, listOf(prefix("$mine/88"))))
        val packet = ipv6("fd80:56c2:e21c:0000:0199:931a:2b3c:4d5e", mine)
        bridge.fromTun(packet, packet.size)
        assertEquals(EthernetBridge.macFor(0x1a2b3c4d5eL, nwid), sent.single().dest)
        assertEquals(ETHERTYPE_IPV6, sent.single().etherType)
    }

    @Test
    fun `6PLANE peers are reached without neighbor discovery`() {
        // fc + (network id high 32 bits xor low 32 bits) + ZeroTier address, /40.
        val nwid32 = (nwid xor (nwid ushr 32)) and 0xffffffffL
        val p = "fc%02x:%04x:%02x11:1111:1111::1".format(nwid32 ushr 24, (nwid32 ushr 8) and 0xffff, nwid32 and 0xff)
        bridge.configure(EthernetBridge.Interface(myMac, listOf(prefix("$p/40"))))
        val dest = "fc%02x:%04x:%02x1a:2b3c:4d5e::1".format(nwid32 ushr 24, (nwid32 ushr 8) and 0xffff, nwid32 and 0xff)
        val packet = ipv6(dest, p)
        bridge.fromTun(packet, packet.size)
        assertEquals(EthernetBridge.macFor(0x1a2b3c4d5eL, nwid), sent.single().dest)
    }

    @Test
    fun `other IPv6 neighbors are solicited and learned from the advertisement`() {
        bridge.configure(EthernetBridge.Interface(myMac, listOf(prefix("2001:db8::1/64"))))
        val packet = ipv6("2001:db8::2", "2001:db8::1")
        bridge.fromTun(packet, packet.size)
        val ns = sent.single()
        assertEquals(0x3333ff000002L, ns.dest)
        assertEquals(135, ns.data[40].toInt() and 0xff)
        assertEquals(255, ns.data[7].toInt() and 0xff)
        assertTrue(checksumOk(ns.data))
        sent.clear()

        val na = ByteArray(32).also {
            it[0] = 136.toByte(); it[4] = 0x60
            ip("2001:db8::2").copyInto(it, 8)
            it[24] = 2; it[25] = 1
            for (i in 0 until 6) it[26 + i] = (peerMac ushr (40 - 8 * i)).toByte()
        }
        bridge.fromNetwork(peerMac, myMac, ETHERTYPE_IPV6, ipv6("2001:db8::1", "2001:db8::2", next = 58, payload = na))
        assertArrayEquals(packet, sent.single().data)
        assertTrue(delivered.isEmpty(), "neighbor discovery never reaches the tun")
    }

    @Test
    fun `a solicitation for our address is advertised back`() {
        bridge.configure(EthernetBridge.Interface(myMac, listOf(prefix("2001:db8::1/64"))))
        val ns = ByteArray(32).also {
            it[0] = 135.toByte()
            ip("2001:db8::1").copyInto(it, 8)
            it[24] = 1; it[25] = 1
            for (i in 0 until 6) it[26 + i] = (peerMac ushr (40 - 8 * i)).toByte()
        }
        bridge.fromNetwork(peerMac, 0x3333ff000001L, ETHERTYPE_IPV6, ipv6("ff02::1:ff00:1", "2001:db8::2", next = 58, payload = ns))
        val na = sent.single()
        assertEquals(peerMac, na.dest)
        assertEquals(136, na.data[40].toInt() and 0xff)
        assertTrue(checksumOk(na.data))
    }

    @Test
    fun `multicast groups are ARP per IPv4 address and solicited-node per IPv6 address`() {
        val groups = bridge.multicastGroups(EthernetBridge.Interface(myMac, listOf(prefix("10.0.0.1/24"), prefix("2001:db8::abcd:ef01/64"))))
        assertEquals(listOf(BROADCAST to 0x0a000001L, 0x3333ffcdef01L to 0L), groups)
    }

    /** The ICMPv6 checksum of [packet] verifies (the sum over the pseudo-header and message is 0xffff). */
    private fun checksumOk(packet: ByteArray): Boolean {
        val icmp = packet.copyOfRange(40, packet.size)
        val stored = ((icmp[2].toInt() and 0xff) shl 8) or (icmp[3].toInt() and 0xff)
        return stored == EthernetBridge.icmpv6Checksum(packet.copyOfRange(8, 24), packet.copyOfRange(24, 40), icmp)
    }
}
