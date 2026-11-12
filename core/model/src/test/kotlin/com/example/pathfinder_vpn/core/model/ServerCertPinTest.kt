package com.example.pathfinder_vpn.core.model

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ServerCertPinTest {
    @Test
    fun `complete fingerprints only`() {
        assertTrue(ServerCertPin.isValid("pin-sha256:" + "A".repeat(43) + "="))
        assertTrue(ServerCertPin.isValid("sha256:" + "ab".repeat(32)))
        assertTrue(ServerCertPin.isValid("sha1:" + "AB".repeat(20)))
        assertTrue(ServerCertPin.isValid("ab".repeat(20)))
        assertFalse(ServerCertPin.isValid("pin-sha256:AAAA"))
        assertFalse(ServerCertPin.isValid("sha256:abcd"))
        assertFalse(ServerCertPin.isValid("md5:" + "ab".repeat(16)))
    }
}
