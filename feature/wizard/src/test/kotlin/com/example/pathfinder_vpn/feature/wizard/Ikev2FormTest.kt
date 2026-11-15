package com.example.pathfinder_vpn.feature.wizard

import com.example.pathfinder_vpn.config.parsers.SswanParser
import com.example.pathfinder_vpn.core.model.CertRef
import com.example.pathfinder_vpn.core.model.ProtocolSettings.Ikev2.Auth
import com.example.pathfinder_vpn.core.model.ProtocolSettings.Ikev2.ServerCa
import com.example.pathfinder_vpn.core.model.SecretRef
import com.example.pathfinder_vpn.core.model.SplitTunnel
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class Ikev2FormTest {
    init { TestStrings.install(R.string::class.java) }

    @Test
    fun `missing fields per authentication type`() {
        assertEquals("Enter the server", Ikev2Form().missing)
        val form = Ikev2Form(server = "vpn.example.com")
        assertEquals("Enter the username", form.missing)
        assertEquals("The port must be from 1 to 65535", form.copy(port = "0").missing)
        assertEquals("Enter the pre-shared key", form.copy(authType = Ikev2AuthType.PSK).missing)
        assertNull(form.copy(authType = Ikev2AuthType.PSK, psk = "k").missing)
        assertEquals("Choose the client certificate", form.copy(authType = Ikev2AuthType.EAP_TLS).missing)
        assertEquals("Enter the password", form.copy(authType = Ikev2AuthType.CERTIFICATE_EAP, certAlias = "a", username = "u").missing)
    }

    @Test
    fun `settings keep secrets in the store`() = runTest {
        val stored = mutableListOf<String>()
        val settings = Ikev2Form(server = " gw ", localId = "me", authType = Ikev2AuthType.PSK, psk = "k", mobike = false)
            .toSettings { stored += it; SecretRef("ref${stored.size}") }
        assertEquals(listOf("k"), stored)
        assertEquals(Auth.Psk(SecretRef("ref1")), settings.auth)
        assertEquals("gw", settings.server)
        assertEquals("me", settings.localId)
        assertNull(settings.remoteId)
        assertEquals(ServerCa.SystemStore, settings.serverCa)
        assertEquals(false, settings.mobike)
    }

    @Test
    fun `sswan import fills the form`() = runTest {
        val profile = SswanParser.parse(
            """{"uuid":"u","name":"Office","type":"ikev2-cert-eap","remote":{"addr":"gw","id":"gw.example.com"},
               "local":{"eap_id":"bob"},"excluded-apps":["com.example.game"],"dns-servers":["10.0.0.1"]}""",
        ).getOrThrow()
        val form = Ikev2Form.from(profile, caLabel = null).copy(password = "pw", certAlias = "alias")
        assertEquals("Office", form.suggestedName)
        assertEquals(Ikev2AuthType.CERTIFICATE_EAP, form.authType)
        assertEquals(SplitTunnel.AppMode.EXCLUDE, form.network.splitTunnel.appMode)
        assertEquals(listOf("10.0.0.1"), form.network.dnsServers)
        val settings = form.toSettings { SecretRef("p") }
        assertEquals(Auth.CertificateAndEap(CertRef("alias"), "bob", SecretRef("p")), settings.auth)
        assertEquals("gw.example.com", settings.remoteId)
    }
}
