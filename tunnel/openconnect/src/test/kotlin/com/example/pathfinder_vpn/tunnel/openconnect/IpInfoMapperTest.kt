package com.example.pathfinder_vpn.tunnel.openconnect

import org.infradead.libopenconnect.LibOpenConnect.IPInfo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class IpInfoMapperTest {
    @Test
    fun `full tunnel with IPv4 and IPv6`() {
        val info = IPInfo().apply {
            addr = "10.10.0.5"
            netmask = "255.255.255.0"
            addr6 = "fd00::5"
            netmask6 = "fd00::5/64"
            DNS.add("10.10.0.1")
            domain = "corp.example.com example.com"
            MTU = 1406
        }
        val config = IpInfoMapper.map("Office", info)
        assertEquals(listOf("10.10.0.5/24", "fd00::5/64"), config.addresses)
        assertEquals(listOf("0.0.0.0/0", "::/0"), config.routes)
        assertEquals(listOf("10.10.0.1"), config.dnsServers)
        assertEquals(listOf("corp.example.com", "example.com"), config.searchDomains)
        assertEquals(1406, config.mtu)
    }

    @Test
    fun `split routes in both notations`() {
        val info = IPInfo().apply {
            addr = "10.10.0.5"
            splitIncludes.addAll(listOf("10.0.0.0/255.0.0.0", "172.16.0.0/12", "fd00::/8", "bogus/255.0.255.0"))
            splitExcludes.add("10.99.0.0/255.255.0.0")
        }
        val config = IpInfoMapper.map("Office", info)
        assertEquals(listOf("10.10.0.5/32"), config.addresses)
        assertEquals(listOf("10.0.0.0/8", "172.16.0.0/12", "fd00::/8"), config.routes)
        assertEquals(listOf("10.99.0.0/16"), config.excludedRoutes)
        assertNull(config.mtu)
    }

    @Test
    fun `netmasks`() {
        assertEquals(0, IpInfoMapper.prefix("0.0.0.0", 32))
        assertEquals(32, IpInfoMapper.prefix("255.255.255.255", 32))
        assertEquals(20, IpInfoMapper.prefix("255.255.240.0", 32))
        assertNull(IpInfoMapper.prefix("255.0.255.0", 32))
        assertNull(IpInfoMapper.prefix("33", 32))
        assertEquals("192.0.2.1/32", IpInfoMapper.cidr("192.0.2.1"))
    }

    @Test
    fun `no address is an error`() {
        assertThrows<IllegalArgumentException> { IpInfoMapper.map("x", IPInfo()) }
    }
}
