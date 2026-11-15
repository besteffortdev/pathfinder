package com.example.pathfinder_vpn.feature.wizard

import com.example.pathfinder_vpn.core.model.ProtocolSettings.SslVpn.Flavor
import com.example.pathfinder_vpn.core.model.SecretRef
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SslVpnFormTest {
    init { TestStrings.install(R.string::class.java) }

    private val complete = SslVpnForm(server = "https://vpn.example.com:8443/staff", username = "alice", password = "pw")

    @Test
    fun `missing fields and bad pins`() {
        assertNotNull(SslVpnForm().missing)
        assertNotNull(complete.copy(server = "vpn example.com").missing)
        // Credentials are optional (asked when connecting), but a password needs its user name.
        assertNull(complete.copy(password = "").missing)
        assertNotNull(complete.copy(username = "").missing)
        val p12 = java.io.ByteArrayOutputStream().also { out ->
            java.security.KeyStore.getInstance("PKCS12").apply { load(null, null) }.store(out, "pw".toCharArray())
        }.toByteArray()
        assertNull(complete.copy(pkcs12 = p12, pkcs12Name = "c.p12", pkcs12Password = "pw").missing)
        assertNotNull(complete.copy(pkcs12 = p12, pkcs12Name = "c.p12", pkcs12Password = "x").missing)
        assertNotNull(complete.copy(serverCertPin = "pin-sha256:AAAA").missing)
        assertNull(complete.copy(serverCertPin = " pin-sha256:" + "A".repeat(43) + "= ").missing)
        assertNull(complete.missing)
    }

    @Test
    fun `settings and name`() = runTest {
        val stored = mutableListOf<String>()
        val form = complete.copy(flavor = Flavor.GLOBALPROTECT, group = " East ", username = " alice ")
        val settings = form.toSettings { stored += it; SecretRef("ref${stored.size}") }
        assertEquals(listOf("alice", "pw"), stored)
        assertEquals(Flavor.GLOBALPROTECT, settings.flavor)
        assertEquals("https://vpn.example.com:8443/staff", settings.server)
        assertEquals("East", settings.group)
        assertEquals(SecretRef("ref1"), settings.usernameRef)
        assertNull(settings.serverCertPin)
        assertEquals("vpn.example.com", form.suggestedName)
    }
}
