package com.pathfinder.vpn.tunnel.orchestrator

import com.pathfinder.vpn.core.model.NetworkOptions
import com.pathfinder.vpn.core.model.SplitTunnel
import com.pathfinder.vpn.tunnel.api.RouteCalculator
import com.pathfinder.vpn.tunnel.api.TunConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TunConfigTest {
    private fun tun(routes: List<String>, dns: List<String> = emptyList()) =
        TunConfig(sessionName = "t", addresses = listOf("10.2.0.2/32"), routes = routes, dnsServers = dns)

    private fun routed(config: TunConfig, address: String) =
        RouteCalculator.subtract(listOf("$address/${if (':' in address) 128 else 32}"), config.excludedRoutes).isNotEmpty()

    @Test
    fun `allow LAN keeps the VPN's own DNS servers in the tunnel`() {
        val lan = NetworkOptions(splitTunnel = SplitTunnel(allowLan = true))
        val engineDns = tun(listOf("0.0.0.0/0", "::/0"), listOf("10.2.0.1", "fd00::1")).merge(lan)
        assertEquals(listOf(true, true, false, false), listOf("10.2.0.1", "fd00::1", "10.2.0.3", "192.168.1.1").map { routed(engineDns, it) })

        // The profile's DNS replaces the engine's, for managed "allow LAN" too.
        val profileDns = tun(listOf("0.0.0.0/0"), listOf("10.2.0.1")).merge(NetworkOptions(dnsServers = listOf("10.64.0.1")), TunnelPolicy(allowLan = true))
        assertEquals(listOf(true, false), listOf("10.64.0.1", "10.2.0.1").map { routed(profileDns, it) })
    }

    @Test
    fun `a route excluded on purpose stays excluded even for DNS`() {
        val split = NetworkOptions(splitTunnel = SplitTunnel(allowLan = true, excludedRoutes = listOf("10.2.0.0/24")))
        assertEquals(false, routed(tun(listOf("0.0.0.0/0"), listOf("10.2.0.1")).merge(split), "10.2.0.1"))
    }

    @Test
    fun `the nudge goes to DNS, else into the first IPv4 route, else into an IPv6 one`() {
        assertEquals("10.2.0.1", tun(listOf("0.0.0.0/0"), listOf("10.2.0.1")).nudgeTarget())
        assertEquals("1.1.1.1", tun(listOf("::/0", "0.0.0.0/0")).nudgeTarget())
        assertEquals("192.168.7.1", tun(listOf("fd00:1::/64", "192.168.7.9/24")).nudgeTarget())
        assertEquals("10.9.9.9", tun(listOf("10.9.9.9/32")).nudgeTarget())
        assertEquals("fd00:1:0:0:0:0:0:1", tun(listOf("fd00:1::/64")).nudgeTarget())
        assertEquals("fd00:1:0:0:0:0:0:5", tun(listOf("fd00:1::5/128")).nudgeTarget())
        assertEquals("2606:4700:4700::1111", tun(listOf("::/0")).nudgeTarget())
        assertEquals(null, tun(emptyList()).nudgeTarget())
    }
}
