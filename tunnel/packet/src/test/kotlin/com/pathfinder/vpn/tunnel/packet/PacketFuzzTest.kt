/*
 * Malformed packets must never throw out of the filter: packets reach it from any app (outbound)
 * and from any host that can reach the tunnel address (inbound), and an exception would end the
 * pipeline thread for that direction. Seeds are valid packets, mutated with a fixed random seed.
 */
package com.pathfinder.vpn.tunnel.packet

import com.pathfinder.vpn.core.model.FilterPolicy
import com.pathfinder.vpn.core.model.FirewallRule
import com.pathfinder.vpn.tunnel.packet.TestPackets.dnsQuery
import com.pathfinder.vpn.tunnel.packet.TestPackets.dnsResponse
import com.pathfinder.vpn.tunnel.packet.TestPackets.icmpEcho
import com.pathfinder.vpn.tunnel.packet.TestPackets.ip4
import com.pathfinder.vpn.tunnel.packet.TestPackets.ip6
import com.pathfinder.vpn.tunnel.packet.TestPackets.tcp
import com.pathfinder.vpn.tunnel.packet.TestPackets.udp
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test

class PacketFuzzTest {
    private val policy = FilterPolicy(
        rules = listOf(
            FirewallRule("tcp", action = FirewallRule.Action.BLOCK).copy(destination = "10.1.0.0/16", protocol = FirewallRule.L4.TCP, ports = "443"),
            FirewallRule("host", action = FirewallRule.Action.BLOCK).copy(destination = "blocked.example.com"),
        ),
        denylist = listOf("ads.example.com"),
        blockDoh = true,
        blockByDefault = true,
    )

    private val seeds = listOf(
        ip4("10.0.0.2", "10.0.0.1", Proto.UDP, udp(40000, 53, dnsQuery(1, "x.ads.example.com", Dns.TYPE_A))),
        ip4("10.0.0.1", "10.0.0.2", Proto.UDP, udp(53, 40000, dnsResponse(1, "blocked.example.com", "10.1.2.3", cname = "c.example.com"))),
        ip4("10.0.0.2", "10.1.2.3", Proto.TCP, tcp(40000, 443, PacketView.TCP_SYN)),
        ip4("10.0.0.2", "8.8.8.8", Proto.TCP, tcp(40000, 853, PacketView.TCP_SYN or PacketView.TCP_ACK, payload = 20)),
        ip4("10.0.0.2", "10.0.0.9", Proto.ICMP, icmpEcho(true)),
        ip6("fd00::2", "fd00::1", Proto.UDP, udp(40000, 53, dnsQuery(2, "y.ads.example.com", Dns.TYPE_AAAA))),
        ip6("fd00::2", "2001:db8::1", Proto.TCP, tcp(40000, 443, PacketView.TCP_SYN)),
    )

    @Test
    fun `mutated and truncated packets never throw`() {
        val random = Random(20261127)
        val filter = PacketFilter(CompiledPolicy(policy, DomainSet.EMPTY) { null }, { _, _, _, _, _ -> 10_100 }, now = { 0L })
        repeat(200_000) { round ->
            val seed = seeds[round % seeds.size]
            val packet = mutate(seed, random)
            val length = if (random.nextInt(4) == 0) random.nextInt(packet.size + 1) else packet.size
            try {
                filter.outbound(packet.copyOf(), length)
                filter.inbound(packet.copyOf(), length)
                filter.remember(packet.copyOf(), 0, length)
                MssClamp.clamp(packet.copyOf(), length, 1280)
            } catch (e: RuntimeException) {
                fail<Unit>("round $round threw on ${packet.copyOf(length).joinToString("") { "%02x".format(it) }}", e)
            }
        }
    }

    private fun mutate(seed: ByteArray, random: Random): ByteArray {
        val out = seed.copyOf()
        repeat(1 + random.nextInt(4)) {
            val at = random.nextInt(out.size)
            out[at] = when (random.nextInt(3)) {
                0 -> random.nextInt(256).toByte()
                1 -> 0xff.toByte()
                else -> 0
            }
        }
        return out
    }
}
