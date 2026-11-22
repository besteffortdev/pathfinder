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
    fun `the key exchange method learned last time is offered first`() {
        val psk = Ikev2(server = "gw", auth = Auth.Psk(ref))
        assertTrue("ke_method=\"14\"" in Ikev2Config.build(psk, mtu = null, password = null, psk = "k", keMethod = 14))
        assertFalse("ke_method" in Ikev2Config.build(psk, mtu = null, password = null, psk = "k"))
        assertFalse("ke_method" in Ikev2Config.build(psk, mtu = null, password = null, psk = "k", keMethod = 0))
    }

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
    fun `post-quantum proposals add ML-KEM after the classic exchange`() {
        fun proposal(mode: Ikev2.PostQuantum, custom: String? = null) =
            Ikev2Config.build(Ikev2(server = "gw", auth = Auth.Psk(ref), postQuantum = mode, ikeProposal = custom), null, null, "k")
                .lineSequence().firstOrNull { it.startsWith("ike_proposal=") }?.removePrefix("ike_proposal=")?.trim('"')

        assertEquals(null, proposal(Ikev2.PostQuantum.OFF))
        val prefer = proposal(Ikev2.PostQuantum.PREFER)!!.split(',')
        assertEquals("default", prefer.last())
        assertTrue(prefer.dropLast(1).all { it.endsWith("-x25519-ecp384-ecp256-modp3072-ke1_mlkem768-ke1_mlkem1024-ke1_none") }, prefer.toString())
        val require = proposal(Ikev2.PostQuantum.REQUIRE)!!.split(',')
        assertTrue(require.all { it.endsWith("-ke1_mlkem768-ke1_mlkem1024") } && "default" !in require, require.toString())
        // A proposal the admin wrote is used as is.
        assertEquals("aes256-sha256-modp2048", proposal(Ikev2.PostQuantum.REQUIRE, "aes256-sha256-modp2048"))
    }

    @Test
    fun `a relayed connection sends from the NAT-T port`() {
        val settings = Ikev2(server = "127.0.0.1", port = 40000, auth = Auth.Psk(ref))
        assertFalse("natt" in Ikev2Config.build(settings, null, null, "k"))
        assertTrue("natt=\"1\"" in Ikev2Config.build(settings, null, null, "k", relayed = true))
    }

    @Test
    fun `missing secrets fail`() {
        assertThrows<IllegalStateException> { Ikev2Config.build(Ikev2(server = "gw", auth = Auth.Psk(ref)), null, null, null) }
        assertThrows<IllegalStateException> { Ikev2Config.build(Ikev2(server = "gw", auth = Auth.EapMd5("a", ref)), null, null, null) }
    }
}
