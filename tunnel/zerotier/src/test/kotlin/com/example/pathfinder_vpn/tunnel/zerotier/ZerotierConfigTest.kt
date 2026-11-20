package com.example.pathfinder_vpn.tunnel.zerotier

import com.example.pathfinder_vpn.core.model.ProtocolSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ZerotierConfigTest {
    private val text = """
        nwid=8056c2e21c000001
        mac=021a2b20af9c
        name=office
        status=1
        type=0
        mtu=2800
        broadcast=1
        revision=12
        addr=10.147.17.5/24
        addr=fd80:56c2:e21c:0000:0199:9311:2233:4455/88
        addr=203.0.113.7/32
        route=0.0.0.0/0,10.147.17.1,0,0
        route=192.168.50.0/24,10.147.17.254,0,0
        route=198.51.100.0/24,10.147.17.254,0,0
        route=172.16.0.0/16,10.147.17.5,0,0
        dns.domain=office.example
        dns.server=10.147.17.53
        sso=0
    """.trimIndent()

    private val settings = ProtocolSettings.Zerotier(networkId = "8056c2e21c000001")

    @Test
    fun `parses the core's lines`() {
        val c = ZerotierConfig.parse(text)
        assertEquals(0x8056c2e21c000001uL.toLong(), c.networkId)
        assertEquals(0x021a2b20af9cL, c.mac)
        assertEquals("office", c.name)
        assertEquals(NetworkConfig.STATUS_OK, c.status)
        assertEquals(listOf("10.147.17.5/24", "fd80:56c2:e21c:0:199:9311:2233:4455/88", "203.0.113.7/32"), c.addresses.map { it.toString() })
        assertEquals(4, c.routes.size)
        assertEquals("10.147.17.254", IpPrefix(c.routes[1].via!!, 32).address)
        assertEquals("office.example", c.dnsDomain)
        assertEquals(listOf("10.147.17.53"), c.dnsServers)
    }

    @Test
    fun `by default private addresses and routes, no default route, the network's DNS`() {
        val tun = ZerotierConfig.tun("Office", ZerotierConfig.parse(text), settings)
        assertEquals(listOf("10.147.17.5/24", "fd80:56c2:e21c:0:199:9311:2233:4455/88"), tun.addresses)
        assertEquals(listOf("10.147.17.0/24", "fd80:56c2:e21c:0:199:9300:0:0/88", "192.168.50.0/24"), tun.routes)
        assertEquals(listOf("10.147.17.53"), tun.dnsServers)
        assertEquals(listOf("office.example"), tun.searchDomains)
        assertEquals(2800, tun.mtu)
        assertTrue(tun.allowUnroutedFamilies)
        assertFalse(tun.requiresTun, "the packet filter's socket works: one packet per read")
    }

    @Test
    fun `allowDefault and allowGlobal open the rest, and DNS can be turned off`() {
        val tun = ZerotierConfig.tun("Office", ZerotierConfig.parse(text), settings.copy(allowDefault = true, allowGlobal = true, allowDns = false))
        assertTrue("203.0.113.7/32" in tun.addresses)
        assertTrue("0.0.0.0/0" in tun.routes)
        assertTrue("198.51.100.0/24" in tun.routes)
        assertTrue(tun.dnsServers.isEmpty() && tun.searchDomains.isEmpty())
    }

    @Test
    fun `a route through this device itself is left out`() {
        val routes = ZerotierConfig.routes(ZerotierConfig.parse(text), settings.copy(allowGlobal = true))
        assertTrue(routes.none { it.target.toString() == "172.16.0.0/16" })
    }

    @Test
    fun `problems name the device to authorize`() {
        val denied = ZerotierConfig.parse(text.replace("status=1", "status=2"))
        val message = ZerotierConfig.problem(denied, settings, "1a2b3c4d5e")!!
        assertTrue("1a2b3c4d5e" in message && "8056c2e21c000001 (office)" in message, message)
        assertNull(ZerotierConfig.problem(ZerotierConfig.parse(text), settings, "x"))
        assertNull(ZerotierConfig.problem(ZerotierConfig.parse(text.replace("status=1", "status=0")), settings, "x"), "still asking")
        val noAddress = ZerotierConfig.parse(text.lines().filterNot { it.startsWith("addr=") }.joinToString("\n"))
        assertTrue("no IP address" in ZerotierConfig.problem(noAddress, settings, "x")!!)
    }

    @Test
    fun `prefixes`() {
        val p = IpPrefix.parse("10.147.17.5/24")!!
        assertEquals("10.147.17.0/24", p.network.toString())
        assertEquals("10.147.17.255", IpPrefix(p.broadcast, 32).address)
        assertTrue(p.contains(IpPrefix.literal("10.147.17.200")!!))
        assertFalse(p.contains(IpPrefix.literal("10.147.18.1")!!))
        assertFalse(IpPrefix.parse("100.64.1.1/10")!!.isGlobal)
        assertFalse(IpPrefix.parse("fc12:3456:78aa::1/40")!!.isGlobal)
        assertTrue(IpPrefix.parse("2001:db8::1/64")!!.isGlobal)
        assertNull(IpPrefix.parse("vpn.example.com/24"), "names are never looked up")
        assertNull(IpPrefix.parse("10.0.0.1/33"))
    }
}
