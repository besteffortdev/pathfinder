package com.example.pathfinder_vpn.tunnel.tailscale

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TailscaleTunTest {
    @Test
    fun `the builder calls become a tun that needs the device itself`() {
        val tun = TailscaleTun().apply {
            setMtu(1280)
            addDnsServer("100.100.100.100")
            addSearchDomain("tail1234.ts.net.")
            addRoute("100.64.0.0", 10)
            addRoute("fd7a:115c:a1e0::", 48)
            addRoute("192.168.50.0", 24)
            excludeRoute("192.168.1.0", 24)
            addAddress("100.101.102.103", 32)
            addAddress("fd7a:115c:a1e0::1234", 128)
        }
        val config = tun.config("Lab tailnet")
        assertEquals(listOf("100.101.102.103/32", "fd7a:115c:a1e0::1234/128"), config.addresses)
        assertEquals(listOf("100.64.0.0/10", "fd7a:115c:a1e0::/48", "192.168.50.0/24"), config.routes)
        assertEquals(listOf("192.168.1.0/24"), config.excludedRoutes)
        assertEquals(listOf("100.100.100.100"), config.dnsServers)
        assertEquals(listOf("tail1234.ts.net"), config.searchDomains)
        assertEquals(1280, config.mtu)
        assertTrue(config.requiresTun)
        assertTrue(config.allowUnroutedFamilies)
    }

    @Test
    fun `no DNS, an odd MTU, duplicates and scoped addresses`() {
        val config = TailscaleTun().apply {
            setMtu(0)
            addAddress("100.101.102.103", 32)
            addAddress("100.101.102.103", 32)
            addDnsServer("fe80::1%wlan0")
            addSearchDomain(" ")
        }.config("t")
        assertEquals(listOf("100.101.102.103/32"), config.addresses)
        assertEquals(listOf("fe80::1"), config.dnsServers)
        assertEquals(emptyList<String>(), config.searchDomains)
        assertEquals(TailscaleTun.DEFAULT_MTU, config.mtu)
    }
}
