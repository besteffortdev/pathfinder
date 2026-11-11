package com.example.pathfinder_vpn.config.parsers

import java.util.Base64
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WireGuardConfParserTest {
    private fun key(seed: Int) = Base64.getEncoder().encodeToString(ByteArray(32) { (it + seed).toByte() })
    private val private = key(1)
    private val public = key(2)
    private val preshared = key(3)

    private fun conf(iface: String = "Address = 10.0.0.2/32", peer: String = "Endpoint = vpn.example.com:51820") = """
        [Interface]
        PrivateKey = $private
        $iface
        [Peer]
        PublicKey = $public
        $peer
    """.trimIndent()

    private fun error(text: String) = WireGuardConfParser.parse(text).exceptionOrNull()?.message.orEmpty()

    @Test
    fun `parses a full wg-quick file`() {
        val text = """
            # office
            [interface]
            PrivateKey=$private
            Address = 10.0.0.2/32, fd00::2/128
            DNS = 10.0.0.1, corp.example.com
            MTU = 1380
            PostUp = iptables -A FORWARD -i %i -j ACCEPT

            [Peer]
            PublicKey = $public   # gateway
            PresharedKey = $preshared
            Endpoint = [2001:db8::1]:51820
            AllowedIPs = 0.0.0.0/0
            AllowedIPs = ::/0
            PersistentKeepalive = 25
        """.trimIndent()

        val expected = WireGuardConf(
            privateKey = private,
            addresses = listOf("10.0.0.2/32", "fd00::2/128"),
            dnsServers = listOf("10.0.0.1"),
            searchDomains = listOf("corp.example.com"),
            mtu = 1380,
            peers = listOf(
                WireGuardConf.Peer(public, preshared, "[2001:db8::1]:51820", listOf("0.0.0.0/0", "::/0"), 25),
            ),
        )
        assertEquals(expected, WireGuardConfParser.parse(text).getOrThrow())
    }

    @Test
    fun `keeps every peer`() {
        val text = conf() + "\n[Peer]\nPublicKey = $preshared\nEndpoint = 192.0.2.1:51820\nPersistentKeepalive = off"
        val peers = WireGuardConfParser.parse(text).getOrThrow().peers
        assertEquals(listOf(public, preshared), peers.map { it.publicKey })
        assertEquals(null, peers[1].persistentKeepalive)
    }

    @Test
    fun `rejects a key that is not 32 bytes of base64`() {
        assertEquals("PrivateKey is not a valid WireGuard key", error(conf().replace(private, "c2hvcnQ=")))
    }

    @Test
    fun `rejects unknown settings with their line number`() {
        assertEquals("Line 6: unknown setting 'AllowedIP' in [peer]", error(conf(peer = "AllowedIP = 0.0.0.0/0")))
    }

    @Test
    fun `rejects missing or malformed required values`() {
        assertEquals("[Interface] needs an Address", error(conf(iface = "")))
        assertEquals("[Peer] needs an Endpoint", error(conf(peer = "")))
        assertEquals("Endpoint 'vpn.example.com' must be host:port", error(conf(peer = "Endpoint = vpn.example.com")))
        assertEquals("Address: '10.0.0.300/32' is not an IP address", error(conf(iface = "Address = 10.0.0.300/32")))
        assertEquals("Address: '10.0.0.2/33' has an invalid prefix length", error(conf(iface = "Address = 10.0.0.2/33")))
        assertTrue(error("PrivateKey = $private").startsWith("Line 1"))
        assertEquals("At least one [Peer] section is required", error("[Interface]\nPrivateKey = $private"))
    }
}
