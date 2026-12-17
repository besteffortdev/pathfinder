package com.pathfinder.vpn.tunnel.openvpn

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DataCipherTest {
    @Test
    fun `only the data cipher is carried into the report`() {
        assertEquals("AES-256-GCM", openVpnDataCipher("123 0 Data Channel: cipher 'AES-256-GCM', peer-id 1"))
        assertNull(openVpnDataCipher("Control Channel: cipher 'AES-256-GCM'"))
        assertNull(openVpnDataCipher("Data Channel: cipher 'unexpected text'"))
    }
}
