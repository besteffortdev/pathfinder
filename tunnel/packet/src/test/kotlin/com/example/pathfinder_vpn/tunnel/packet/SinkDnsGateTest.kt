package com.example.pathfinder_vpn.tunnel.packet

import com.example.pathfinder_vpn.tunnel.packet.TestPackets.dnsQuery
import com.example.pathfinder_vpn.tunnel.packet.TestPackets.ip4
import com.example.pathfinder_vpn.tunnel.packet.TestPackets.ip6
import com.example.pathfinder_vpn.tunnel.packet.TestPackets.tcp
import com.example.pathfinder_vpn.tunnel.packet.TestPackets.udp
import java.net.InetAddress
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SinkDnsGateTest {
    private val ownUid = 10_334
    private var owner = ownUid
    private val gate = SinkDnsGate(
        listOf(InetAddress.getByName("192.0.2.53").address, InetAddress.getByName("100::53").address),
        ownUid,
    ) { _, _, _, _, _ -> owner }

    private fun check(packet: ByteArray) = gate.check(PacketView().also { it.parse(packet, packet.size) })

    private val query = dnsQuery(1, "vpn.example.com", Dns.TYPE_A)

    @Test
    fun `only this app's DNS queries to a sink get an answer`() {
        assertEquals(SinkDnsGate.Result.ANSWER, check(ip4("10.255.255.254", "192.0.2.53", Proto.UDP, udp(40000, 53, query))))
        assertEquals(SinkDnsGate.Result.ANSWER, check(ip6("fd00:ffff:ffff:ffff::1", "100::53", Proto.UDP, udp(40000, 53, query))))

        owner = 10_100 // another app: stays blocked
        assertEquals(SinkDnsGate.Result.DROP, check(ip4("10.255.255.254", "192.0.2.53", Proto.UDP, udp(40000, 53, query))))

        owner = -1 // not known yet: ask again rather than answer
        assertEquals(SinkDnsGate.Result.ASK_AGAIN, check(ip4("10.255.255.254", "192.0.2.53", Proto.UDP, udp(40000, 53, query))))
    }

    @Test
    fun `anything else on the blocking tun is dropped, even from this app`() {
        assertEquals(SinkDnsGate.Result.DROP, check(ip4("10.255.255.254", "1.1.1.1", Proto.UDP, udp(40000, 53, query))))
        assertEquals(SinkDnsGate.Result.DROP, check(ip4("10.255.255.254", "192.0.2.53", Proto.UDP, udp(40000, 5353, query))))
        assertEquals(SinkDnsGate.Result.DROP, check(ip4("10.255.255.254", "192.0.2.53", Proto.TCP, tcp(40000, 53, PacketView.TCP_SYN))))
        assertEquals(SinkDnsGate.Result.DROP, check(ip4("10.255.255.254", "192.0.2.53", Proto.UDP, udp(40000, 53, byteArrayOf(1, 2, 3)))))
    }
}
