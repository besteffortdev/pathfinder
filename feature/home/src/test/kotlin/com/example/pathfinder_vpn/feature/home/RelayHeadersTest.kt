package com.example.pathfinder_vpn.feature.home

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RelayHeadersTest {
    @Test
    fun `one header per line, blank lines ignored`() {
        assertEquals(mapOf("X-A" to "b c", "Y" to "z:1"), parseHeaders("X-A: b c\n\n  Y:z:1  "))
        assertEquals(emptyMap<String, String>(), parseHeaders(" \n"))
    }

    @Test
    fun `a line without a valid name is refused`() {
        assertNull(parseHeaders("no colon"))
        assertNull(parseHeaders("bad name: x"))
        assertNull(parseHeaders(": x"))
    }
}
