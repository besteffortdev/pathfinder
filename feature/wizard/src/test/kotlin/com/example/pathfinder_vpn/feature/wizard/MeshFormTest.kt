package com.example.pathfinder_vpn.feature.wizard

import com.example.pathfinder_vpn.core.model.ProtocolSettings.Netbird
import com.example.pathfinder_vpn.core.model.ProtocolSettings.Tailscale
import com.example.pathfinder_vpn.core.model.SecretRef
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MeshFormTest {
    init { TestStrings.install(R.string::class.java) }

    @Test
    fun `the main page signs in to the cloud and ignores a key it never shows`() = runTest {
        val form = MeshForm(key = "KEY", deviceName = " phone ")
        assertTrue(form.signsIn)
        assertNull(form.missing)
        assertEquals(Netbird(deviceName = "phone"), form.toSettings { SecretRef("k") })
        assertEquals("NetBird", form.suggestedName)
    }

    @Test
    fun `manual setup with a key registers on connect, without one it signs in`() = runTest {
        val withKey = MeshForm(serverUrl = "https://nb.example.com", key = "KEY", manual = true)
        assertFalse(withKey.signsIn)
        assertEquals(Netbird("https://nb.example.com", SecretRef("k")), withKey.toSettings { SecretRef("k") })
        assertEquals("nb.example.com", withKey.suggestedName)
        assertTrue(withKey.copy(key = " ").signsIn)
    }

    @Test
    fun `bad input is reported`() {
        assertEquals(
            "The server must be an https:// URL, e.g. https://netbird.example.com",
            MeshForm(serverUrl = "nb.example.com", manual = true).missing,
        )
        assertEquals("The setup key must not contain spaces", MeshForm(key = "a b", manual = true).missing)
        assertEquals("The device name can be at most 64 characters", MeshForm(deviceName = "x".repeat(65)).missing)
    }

    @Test
    fun `editing opens the manual page with the saved values`() {
        val form = MeshForm.from(Netbird(deviceName = "phone"), key = null)
        assertEquals(MeshForm(deviceName = "phone", manual = true), form)
    }

    @Test
    fun `tailscale uses its own server, key and limits`() = runTest {
        val cloud = MeshForm(Mesh.TAILSCALE, key = "KEY")
        assertEquals(Tailscale(), cloud.toSettings { SecretRef("k") })
        assertEquals("Tailscale", cloud.suggestedName)
        val headscale = MeshForm(Mesh.TAILSCALE, serverUrl = "https://hs.example.com", key = "KEY", deviceName = "phone", manual = true)
        assertEquals(Tailscale("https://hs.example.com", SecretRef("k"), "phone"), headscale.toSettings { SecretRef("k") })
        assertEquals(headscale, MeshForm.from(Tailscale("https://hs.example.com", SecretRef("k"), "phone"), "KEY"))
        assertEquals("The auth key must not contain spaces", MeshForm(Mesh.TAILSCALE, key = "a b").missing)
        assertEquals("The device name can be at most 63 characters", MeshForm(Mesh.TAILSCALE, deviceName = "x".repeat(64)).missing)
    }
}
