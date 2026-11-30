package com.pathfinder.vpn.tunnel.api

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TunAddressSourceTest {
    @Test
    fun `host prefixes are dropped, wider ones kept`() {
        assertEquals("10.2.0.2", displayAddress("10.2.0.2/32"))
        assertEquals("fd00::2", displayAddress("fd00::2/128"))
        assertEquals("10.8.0.6/24", displayAddress("10.8.0.6/24"))
        assertEquals("fd7a:115c:a1e0::1/64", displayAddress("fd7a:115c:a1e0::1/64"))
        assertEquals("100.64.0.5", displayAddress("100.64.0.5"))
    }
}
