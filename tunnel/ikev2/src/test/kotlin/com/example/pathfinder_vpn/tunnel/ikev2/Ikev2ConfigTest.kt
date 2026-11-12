package com.example.pathfinder_vpn.tunnel.ikev2

import com.example.pathfinder_vpn.core.model.CertRef
import com.example.pathfinder_vpn.core.model.ProtocolSettings.Ikev2
import com.example.pathfinder_vpn.core.model.ProtocolSettings.Ikev2.Auth
import com.example.pathfinder_vpn.core.model.SecretRef
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class Ikev2ConfigTest {
    private val ref = SecretRef("s")

    @Test
    fun `psk profile`() {
        val text = Ikev2Config.build(
            Ikev2(server = "vpn.example.com", localId = "phone@example.com", auth = Auth.Psk(ref)),
            mtu = null, password = null, psk = "s3cret",
        )
        assertEquals(
            """
            global {
            language="en"
            mtu="1400"
            crl="1"
            ocsp="1"
            rsa_pss="0"
            }
            connection {
            type="ikev2-psk"
            server="vpn.example.com"
            port="500"
            local_id="phone@example.com"
            certreq="0"
            mobike="1"
            psk="s3cret"
            }

            """.trimIndent(),
            text,
        )
    }

    @Test
    fun `eap methods are restricted and values escaped`() {
        val text = Ikev2Config.build(
            Ikev2(server = "gw", auth = Auth.EapMschapv2("alice", ref), mobike = false, ikeProposal = "aes256-sha256-modp2048"),
            mtu = 1280, password = "pa\"ss\\word", psk = null,
        )
        assertTrue("type=\"ikev2-eap\"" in text)
        assertTrue("eap_method=\"mschapv2\"" in text)
        assertTrue("username=\"alice\"" in text)
        assertTrue("password=\"pa\\\"ss\\\\word\"" in text)
        assertTrue("mtu=\"1280\"" in text)
        assertTrue("mobike=\"0\"" in text)
        assertTrue("ike_proposal=\"aes256-sha256-modp2048\"" in text)
        assertFalse("esp_proposal" in text)
    }

    @Test
    fun `certificate types`() {
        val cert = CertRef("alias")
        assertEquals("ikev2-cert", Ikev2Config.type(Auth.Certificate(cert)))
        assertEquals("ikev2-eap-tls", Ikev2Config.type(Auth.EapTls(cert)))
        assertEquals("ikev2-cert-eap", Ikev2Config.type(Auth.CertificateAndEap(cert, "bob", ref)))
        val text = Ikev2Config.build(Ikev2(server = "gw", auth = Auth.CertificateAndEap(cert, "bob", ref)), null, "pw", null)
        assertTrue("username=\"bob\"" in text)
        assertFalse("eap_method" in text) // the server picks the EAP method
        assertTrue("certreq=\"1\"" in text)
    }

    @Test
    fun `missing secrets fail`() {
        assertThrows<IllegalStateException> { Ikev2Config.build(Ikev2(server = "gw", auth = Auth.Psk(ref)), null, null, null) }
        assertThrows<IllegalStateException> { Ikev2Config.build(Ikev2(server = "gw", auth = Auth.EapMd5("a", ref)), null, null, null) }
    }
}
