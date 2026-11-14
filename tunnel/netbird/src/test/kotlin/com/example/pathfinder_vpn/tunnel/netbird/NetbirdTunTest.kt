package com.example.pathfinder_vpn.tunnel.netbird

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NetbirdTunTest {
    @Test
    fun `NetBird's interface settings become a tun that needs the device itself`() {
        val config = NetbirdTun.config("Office mesh", "100.92.1.2/16", "", 1280, "100.92.255.254", "netbird.cloud;corp.example", "100.92.0.0/16;10.10.0.0/24")
        assertEquals(listOf("100.92.1.2/16"), config.addresses)
        assertEquals(listOf("100.92.0.0/16", "10.10.0.0/24"), config.routes)
        assertEquals(listOf("100.92.255.254"), config.dnsServers)
        assertEquals(listOf("netbird.cloud", "corp.example"), config.searchDomains)
        assertTrue(config.requiresTun)
        assertTrue(config.allowUnroutedFamilies)
    }

    @Test
    fun `no DNS, an odd MTU and an IPv6 address`() {
        val config = NetbirdTun.config("m", "100.92.1.2/16", "fd00:1234::2/64", 0, "", "", "100.92.0.0/16")
        assertEquals(listOf("100.92.1.2/16", "fd00:1234::2/64"), config.addresses)
        assertEquals(emptyList<String>(), config.dnsServers)
        assertEquals(NetbirdTun.DEFAULT_MTU, config.mtu)
    }

    @Test
    fun `route and address changes keep the rest`() {
        val config = NetbirdTun.config("m", "100.92.1.2/16", "fd00::2/64", 1280, "100.92.255.254", "a.example", "100.92.0.0/16")
        val rerouted = NetbirdTun.rerouted(config, "100.92.0.0/16;192.168.50.0/24", "")
        assertEquals(listOf("100.92.0.0/16", "192.168.50.0/24"), rerouted.routes)
        assertEquals(emptyList<String>(), rerouted.searchDomains)
        assertEquals(config.dnsServers, rerouted.dnsServers)

        assertEquals(listOf("fd00::2/64", "100.92.7.7/16"), NetbirdTun.readdressed(config, "100.92.7.7/16", v6 = false).addresses)
        assertEquals(listOf("100.92.1.2/16"), NetbirdTun.readdressed(config, "", v6 = true).addresses)
    }

    @Test
    fun `interface lines use the format NetBird parses`() {
        assertEquals(
            "wlan0 30 1500 true true false false true | 10.1.10.131/24 fe80::1/64",
            NetbirdTun.interfaceLine("wlan0", 30, 1500, up = true, broadcast = true, loopback = false, pointToPoint = false, multicast = true, addresses = listOf("10.1.10.131/24", "fe80::1/64")),
        )
    }
}
