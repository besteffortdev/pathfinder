package com.pathfinder.vpn.tunnel.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class VpnLinksTest {
    private val links = VpnLinks()

    @Test
    fun `handoff waits for properties then ignores late callbacks from the old VPN`() {
        links.available(1)
        links.properties(1, "tun0")
        val original = links.current.value
        links.available(2)
        assertNull(links.current.value)
        links.properties(2, "tun0")
        assertNotEquals(original, links.current.value)
        links.properties(1, "tun1")
        links.lost(1)
        assertEquals(VpnLink(2, "tun0"), links.current.value)
    }

    @Test
    fun `a network can change interfaces and losing it clears the confirmation`() {
        links.available(1)
        links.properties(1, "tun0")
        links.properties(1, "tun1")
        assertEquals(VpnLink(1, "tun1"), links.current.value)
        links.lost(1)
        links.properties(1, "tun1")
        assertNull(links.current.value)
    }
}
