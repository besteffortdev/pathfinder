package com.pathfinder.vpn.tunnel.service

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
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

    @Test
    fun `a tun rebuilt during the wait is waited for instead of failing the attempt`() = runTest {
        val routes = PendingRoutes(links.current)
        routes.replaced(previous = null)
        val waiting = async { routes.await() }
        runCurrent()
        // The engine rebuilds its tun just as Android reports the first one.
        links.available(1)
        links.properties(1, "tun0")
        routes.replaced(previous = links.current.value)
        runCurrent()
        assertFalse(waiting.isCompleted)

        links.properties(1, "tun1")
        runCurrent()
        assertTrue(waiting.isCompleted)
        routes.await() // nothing pending any more
    }

    @Test
    fun `without a report for the new tun the wait goes on`() = runTest {
        links.available(1)
        links.properties(1, "tun0")
        val routes = PendingRoutes(links.current)
        routes.replaced(previous = links.current.value)
        assertNull(withTimeoutOrNull(3_000) { routes.await() })
    }
}
