package com.pathfinder.vpn.tunnel.api

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RouteCalculatorTest {
    @Test
    fun `excluding a quarter leaves the other three quarters as two prefixes`() {
        assertEquals(
            listOf("0.0.0.0/2", "128.0.0.0/1"),
            RouteCalculator.subtract(listOf("0.0.0.0/0"), listOf("64.0.0.0/2")),
        )
    }

    @Test
    fun `excluding the LAN from a full tunnel covers everything else exactly once`() {
        val routes = RouteCalculator.subtract(listOf("0.0.0.0/0"), RouteCalculator.LAN)
        assertEquals(false, "10.0.0.0/8" in routes)
        // Sizes add up: 2^32 minus the excluded IPv4 ranges.
        val excluded = listOf(8, 12, 16, 16, 4).sumOf { 1L shl (32 - it) }
        assertEquals((1L shl 32) - excluded, routes.sumOf { 1L shl (32 - it.substringAfter('/').toInt()) })
        assertEquals(true, "192.169.0.0/16" in routes)
        assertEquals(true, "192.160.0.0/13" in routes)
    }

    @Test
    fun `unrelated, covering and other-family exclusions`() {
        assertEquals(listOf("10.0.0.0/8"), RouteCalculator.subtract(listOf("10.0.0.0/8"), listOf("192.168.0.0/16", "fc00::/7")))
        assertEquals(emptyList<String>(), RouteCalculator.subtract(listOf("10.1.0.0/16"), listOf("10.0.0.0/8")))
        assertEquals(emptyList<String>(), RouteCalculator.subtract(listOf("10.0.0.0/8"), listOf("10.0.0.0/8")))
    }

    @Test
    fun `IPv6 routes are split too, and host bits are cleared`() {
        assertEquals(listOf("8000:0:0:0:0:0:0:0/1"), RouteCalculator.subtract(listOf("::/0"), listOf("::/1")))
        assertEquals(listOf("10.0.0.0/24"), RouteCalculator.subtract(listOf("10.0.0.7/24"), emptyList()))
    }

    @Test
    fun `only literals with a valid prefix are CIDRs`() {
        assertEquals(true, RouteCalculator.isCidr("192.168.0.0/16"))
        assertEquals(true, RouteCalculator.isCidr("fd00::1"))
        assertEquals(false, RouteCalculator.isCidr("10.0.0.0/33"))
        assertEquals(false, RouteCalculator.isCidr("example.com/24"))
        assertEquals(false, RouteCalculator.isCidr("10.0.0.0/x"))
    }

    @Test
    fun `without cuts an address out of the range that holds it and leaves the others as written`() {
        val kept = RouteCalculator.without(RouteCalculator.LAN, listOf("10.2.0.1", "1.1.1.1", "not an address"))
        assertEquals(RouteCalculator.LAN.drop(1), kept.takeLast(RouteCalculator.LAN.size - 1))
        assertEquals(24, kept.size - (RouteCalculator.LAN.size - 1)) // 10.0.0.0/8 without one /32
        assertEquals(emptyList<String>(), RouteCalculator.subtract(listOf("10.0.0.0/8"), kept + "10.2.0.1/32"))
        assertEquals(listOf("10.2.0.1/32"), RouteCalculator.subtract(listOf("10.2.0.1/32"), kept))
    }
}
