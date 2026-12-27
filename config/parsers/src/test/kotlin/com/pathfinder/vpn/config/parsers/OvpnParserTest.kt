package com.pathfinder.vpn.config.parsers

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OvpnParserTest {
    private val typical = """
        # Exported by an access server
        client
        dev tun
        proto tcp
        remote ovpn1.example.com 443
        remote ovpn2.example.com 1194 udp
        resolv-retry infinite
        nobind
        persist-tun
        remote-cert-tls server
        auth-user-pass
        verb 3
        script-security 2
        up /etc/openvpn/update-resolv-conf
        key-direction 1
        <ca>
        -----BEGIN CERTIFICATE-----
        CA
        -----END CERTIFICATE-----
        </ca>
        <cert>
        CERT
        </cert>
        <key>
        -----BEGIN PRIVATE KEY-----
        KEY
        -----END PRIVATE KEY-----
        </key>
        <tls-crypt>
        TLSCRYPT
        </tls-crypt>
    """.trimIndent()

    private fun ok(text: String) = OvpnParser.parse(text).getOrThrow()
    private fun error(text: String) = OvpnParser.parse(text).exceptionOrNull()?.message

    @Test
    fun `splits a typical file into config and key material`() {
        val parsed = ok(typical)
        assertEquals(
            listOf(OvpnConfig.Remote("ovpn1.example.com", 443, "tcp"), OvpnConfig.Remote("ovpn2.example.com", 1194, "udp")),
            parsed.remotes,
        )
        assertTrue(parsed.needsCredentials)
        assertTrue(parsed.hasClientCert)
        assertFalse(parsed.keyEncrypted)
        assertFalse(parsed.needsCertificate)
        assertEquals(listOf("Ignored 'script-security': scripts cannot run on Android", "Ignored 'up': scripts cannot run on Android"), parsed.warnings)
        assertEquals("<key>\n-----BEGIN PRIVATE KEY-----\nKEY\n-----END PRIVATE KEY-----\n</key>\n<tls-crypt>\nTLSCRYPT\n</tls-crypt>\n", parsed.keyMaterial)
        assertFalse("KEY" in parsed.config.replace("key-direction", ""))
        assertFalse("verb" in parsed.config)
        assertTrue("<ca>\n-----BEGIN CERTIFICATE-----\nCA\n-----END CERTIFICATE-----\n</ca>" in parsed.config)
        assertTrue("<cert>\nCERT\n</cert>" in parsed.config)
    }

    @Test
    fun `lifts inline credentials out of the file`() {
        val parsed = ok("client\ndev tun\nremote vpn.example.com\n<auth-user-pass>\njdoe\nse cret\n</auth-user-pass>\n")
        assertEquals("jdoe", parsed.username)
        assertEquals("se cret", parsed.password)
        assertTrue(parsed.needsCredentials)
        assertFalse("jdoe" in parsed.config)
        assertTrue("auth-user-pass\n" in parsed.config)
        assertTrue(parsed.needsCredentials && !parsed.needsCertificate)
        assertEquals(listOf(OvpnConfig.Remote("vpn.example.com", 1194, "udp")), parsed.remotes)
    }

    @Test
    fun `knows when only a device certificate can work`() {
        val parsed = ok("client\ndev tun\nport 1195\nproto udp6\nremote 192.0.2.1\n<ca>\nCA\n</ca>\n<key>\n-----BEGIN ENCRYPTED PRIVATE KEY-----\n</key>\n")
        assertTrue(parsed.needsCertificate)
        assertTrue(parsed.keyEncrypted)
        assertEquals(listOf(OvpnConfig.Remote("192.0.2.1", 1195, "udp")), parsed.remotes)
    }

    @Test
    fun `reads remotes inside connection blocks`() {
        val parsed = ok("client\ndev tun\n<connection>\nremote a.example.com 443 tcp-client\n</connection>\n<connection>\nremote b.example.com\n</connection>\n")
        assertEquals(listOf("a.example.com" to "tcp", "b.example.com" to "udp"), parsed.remotes.map { it.host to it.proto })
        assertTrue("<connection>\nremote a.example.com 443 tcp-client\n</connection>" in parsed.config)
    }

    @Test
    fun `a credentials file is replaced by asking`() {
        val parsed = ok("client\ndev tun\nremote h\nremote-cert-tls server\nauth-user-pass creds.txt\nmanagement 127.0.0.1 7505\n")
        assertEquals(listOf("The username and password file was ignored: enter them in the app instead"), parsed.warnings)
        assertEquals("client\ndev tun\nremote h\nremote-cert-tls server\nauth-user-pass\n", parsed.config)
    }

    @Test
    fun `warns when nothing checks that the certificate is the server's`() {
        val bare = ok("client\ndev tun\nremote h\n<ca>\nCA\n</ca>\n")
        assertTrue(bare.warnings.single().startsWith("The server's certificate is only checked against the CA"))
        listOf("remote-cert-tls server", "verify-x509-name vpn.example.com name", "peer-fingerprint AB:CD").forEach { check ->
            assertEquals(emptyList<String>(), ok("client\ndev tun\nremote h\n$check\n").warnings, check)
        }
        assertEquals(emptyList<String>(), ok("client\ndev tun\nremote h\n<peer-fingerprint>\nAB:CD\n</peer-fingerprint>\n").warnings)
        assertEquals(emptyList<String>(), ok("dev tun\nremote h\n<secret>\nS\n</secret>\n").warnings)
    }

    @Test
    fun `warns when the TLS settings rule out the post-quantum key exchange`() {
        fun warnings(extra: String) = ok("client\ndev tun\nremote h\nremote-cert-tls server\n$extra\n").warnings
        assertEquals(emptyList<String>(), warnings("tls-groups X25519MLKEM768:X25519"))
        assertTrue(warnings("tls-groups X25519:secp256r1").single().contains("post-quantum"))
        assertTrue(warnings("tls-version-max 1.2").single().contains("TLS 1.3"))
        assertEquals(emptyList<String>(), warnings("tls-version-min 1.2"))
    }

    @Test
    fun `explains what cannot work`() {
        val client = "client\nremote h\n"
        assertEquals("TAP (layer 2) tunnels are not supported on Android: ask for a TUN configuration", error(client + "dev tap0"))
        assertEquals("'ca ca.crt' points to a separate file: paste the file into the .ovpn as <ca>...</ca>", error(client + "dev tun\nca ca.crt"))
        assertEquals("'tls-auth ta.key' points to a separate file: paste the file into the .ovpn as <tls-auth>...</tls-auth>", error(client + "dev tun\ntls-auth ta.key 1"))
        assertEquals("This is an OpenVPN server configuration, not a client one", error("dev tun\nserver 10.8.0.0 255.255.255.0\n"))
        assertEquals("There is no 'remote' server in the configuration", error("client\ndev tun\n"))
        assertEquals("Not an OpenVPN client configuration: there is no 'dev tun' line", error("[Interface]\nPrivateKey = x\n"))
        assertEquals("<key> is not closed with </key>", error(client + "dev tun\n<key>\nKEY\n"))
        assertEquals("'remote h': '99999' is not a port", error("client\ndev tun\nremote h 99999\n"))
        assertEquals("'pkcs11-providers' (smart card) is not supported: use a certificate from the Android credential store", error(client + "dev tun\npkcs11-providers /x.so"))
    }

    @Test
    fun `tokens follow OpenVPN quoting`() {
        assertEquals(listOf("setenv", "A B", "c'd", "e\\f"), OvpnParser.tokens("""setenv "A B" c\'d 'e\f'"""))
    }

    @Test
    fun `a comment may follow the arguments, but not start inside a word or quotes`() {
        assertEquals(listOf("remote", "vpn.example.com", "1194"), OvpnParser.tokens("remote vpn.example.com 1194 # main server"))
        assertEquals(listOf("port", "1194"), OvpnParser.tokens("port 1194 ;old \"unclosed"))
        assertEquals(listOf("a#b", "c;", "# d", "#e"), OvpnParser.tokens("a#b c; \"# d\" \\#e"))
        assertEquals(emptyList<String>(), OvpnParser.tokens("  # only a comment"))
    }
}
