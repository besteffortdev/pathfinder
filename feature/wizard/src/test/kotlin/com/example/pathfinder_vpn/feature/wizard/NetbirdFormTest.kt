package com.example.pathfinder_vpn.feature.wizard

import com.example.pathfinder_vpn.core.model.ProtocolSettings.Netbird
import com.example.pathfinder_vpn.core.model.SecretRef
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NetbirdFormTest {
    @Test
    fun `the main page signs in to the cloud and ignores a key it never shows`() = runTest {
        val form = NetbirdForm(setupKey = "KEY", deviceName = " phone ")
        assertTrue(form.signsIn)
        assertNull(form.missing)
        assertEquals(Netbird(deviceName = "phone"), form.toSettings { SecretRef("k") })
        assertEquals("NetBird", form.suggestedName)
    }

    @Test
    fun `manual setup with a key registers on connect, without one it signs in`() = runTest {
        val withKey = NetbirdForm(managementUrl = "https://nb.example.com", setupKey = "KEY", manual = true)
        assertFalse(withKey.signsIn)
        assertEquals(Netbird("https://nb.example.com", SecretRef("k")), withKey.toSettings { SecretRef("k") })
        assertEquals("nb.example.com", withKey.suggestedName)
        assertTrue(withKey.copy(setupKey = " ").signsIn)
    }

    @Test
    fun `bad input is reported`() {
        assertEquals(
            "The management server must be an https:// URL, e.g. https://netbird.example.com",
            NetbirdForm(managementUrl = "nb.example.com", manual = true).missing,
        )
        assertEquals("The setup key must not contain spaces", NetbirdForm(setupKey = "a b", manual = true).missing)
        assertEquals("The device name can be at most 64 characters", NetbirdForm(deviceName = "x".repeat(65)).missing)
    }

    @Test
    fun `editing opens the manual page with the saved values`() {
        val form = NetbirdForm.from(Netbird(deviceName = "phone"), setupKey = null)
        assertEquals(NetbirdForm(deviceName = "phone", manual = true), form)
    }
}
