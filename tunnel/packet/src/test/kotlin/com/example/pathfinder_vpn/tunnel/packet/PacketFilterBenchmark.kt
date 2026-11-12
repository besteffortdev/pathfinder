package com.example.pathfinder_vpn.tunnel.packet

import com.example.pathfinder_vpn.core.model.FilterPolicy
import com.example.pathfinder_vpn.core.model.FirewallRule
import com.example.pathfinder_vpn.tunnel.packet.TestPackets.dnsQuery
import com.example.pathfinder_vpn.tunnel.packet.TestPackets.ip4
import com.example.pathfinder_vpn.tunnel.packet.TestPackets.tcp
import com.example.pathfinder_vpn.tunnel.packet.TestPackets.udp
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Rough JVM throughput of the per-packet decisions, printed for comparison between changes
 * (design 13, Phase 9: "with benchmarks"). The thresholds only catch accidental slow paths;
 * a phone is several times slower than a desktop JVM.
 */
class PacketFilterBenchmark {
    private fun measure(name: String, packets: List<ByteArray>, filter: PacketFilter, outbound: Boolean = true): Double {
        val run = { n: Int -> repeat(n) { i -> val p = packets[i % packets.size]; if (outbound) filter.outbound(p, p.size) else filter.inbound(p, p.size) } }
        run(200_000) // warm-up
        val count = 2_000_000
        val start = System.nanoTime()
        run(count)
        val perSecond = count / ((System.nanoTime() - start) / 1e9)
        println("PacketFilterBenchmark: $name: ${"%.2f".format(perSecond / 1e6)} M packets/s")
        return perSecond
    }

    private fun rules(n: Int) = List(n) { i ->
        FirewallRule("r$i", action = FirewallRule.Action.BLOCK, destination = "10.${i / 250}.${i % 250}.0/24", protocol = FirewallRule.L4.TCP, ports = "443")
    }

    @Test
    fun throughput() {
        val flows = List(256) { i -> ip4("10.0.0.2", "192.0.2.${i % 250}", Proto.TCP, tcp(30000 + i, 443, PacketView.TCP_ACK, payload = 1300)) }
        val noRules = PacketFilter(CompiledPolicy(FilterPolicy(), DomainSet.EMPTY) { null }, { _, _, _, _, _ -> -1 })
        val bulk = measure("no rules, 1.3 kB TCP", flows, noRules)

        val ruled = PacketFilter(CompiledPolicy(FilterPolicy(rules = rules(200)), DomainSet.EMPTY) { null }, { _, _, _, _, _ -> -1 })
        val cached = measure("200 rules, 256 cached flows", flows, ruled)

        val blocklist = DomainSet.Builder().apply { repeat(1_000_000) { add("host$it.ads$it.example") } }.build()
        val dns = PacketFilter(CompiledPolicy(FilterPolicy(blockLists = true), blocklist) { null }, { _, _, _, _, _ -> -1 })
        val queries = List(256) { i ->
            ip4("10.0.0.2", "10.0.0.1", Proto.UDP, udp(40000 + i, 53, dnsQuery(i, if (i % 2 == 0) "host$i.ads$i.example" else "www.site$i.example.org", Dns.TYPE_A)))
        }
        val lookups = measure("DNS queries against 1M blocked domains", queries, dns)

        assertTrue(bulk > 1e6 && cached > 2e5 && lookups > 5e4, "the filter got much slower")
    }
}
