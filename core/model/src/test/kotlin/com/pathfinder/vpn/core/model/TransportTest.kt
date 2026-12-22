package com.pathfinder.vpn.core.model

import com.pathfinder.vpn.core.model.TransportEndpoints.Mode
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TransportTest {
    private val ref = SecretRef("k")
    private val wg = ProtocolSettings.WireGuard(
        privateKeyRef = ref,
        addresses = listOf("10.0.0.2/32"),
        peers = listOf(ProtocolSettings.WireGuard.Peer("pub", endpoint = "vpn.example.com:51820", allowedIps = listOf("0.0.0.0/0"))),
    )
    private val ike = ProtocolSettings.Ikev2(server = "gw.example.com", auth = ProtocolSettings.Ikev2.Auth.Psk(ref))
    private val ws = Transport.WebSocket(url = "wss://relay.example.com/secret")

    private val ovpn = """
        client
        dev tun
        proto tcp
        remote vpn.example.com 443
        remote backup.example.com 1194 udp
        remote-random
        explicit-exit-notify 1
        <ca>
        -----BEGIN CERTIFICATE-----
        remote not-a-directive 1
        -----END CERTIFICATE-----
        </ca>
        verify-x509-name vpn.example.com name
    """.trimIndent()

    @Test
    fun `targets per protocol`() {
        assertEquals("vpn.example.com:51820", TransportEndpoints.target(wg))
        assertEquals("gw.example.com:4500", TransportEndpoints.target(ike))
        assertEquals("gw.example.com:4501", TransportEndpoints.target(ike.copy(port = 4501)))
        assertEquals("vpn.example.com:443", TransportEndpoints.target(ProtocolSettings.OpenVpn(ovpn)))
        assertNull(TransportEndpoints.target(ProtocolSettings.Netbird()))
    }

    @Test
    fun `two wireguard endpoints need an explicit target`() {
        val two = wg.copy(peers = wg.peers + wg.peers.first().copy(publicKey = "b", endpoint = "other:1"))
        assertNull(TransportEndpoints.target(two))
        assertNotNull(transportProblem(ws, two))
        assertNull(transportProblem(ws.copy(target = "10.0.0.1:51820"), two))
    }

    @Test
    fun `openvpn remote from connection blocks, defaults and proto`() {
        val blocks = "client\nport 1195\n<connection>\nremote a.example\nproto tcp-client\n</connection>\n<connection>\nremote b.example 1\n</connection>\n"
        assertEquals(TransportEndpoints.Remote("a.example", 1195, true), TransportEndpoints.openVpnRemote(blocks))
        assertEquals(TransportEndpoints.Remote("c", 1194, false), TransportEndpoints.openVpnRemote("remote c"))
        assertEquals(TransportEndpoints.Remote("c", 1194, true), TransportEndpoints.openVpnRemote("remote c 1194 tcp"))
        assertNull(TransportEndpoints.openVpnRemote("client\n<ca>\nremote x 1\n</ca>\n"))
    }

    @Test
    fun `mode follows the protocol unless forced`() {
        assertEquals(Mode.TCP, TransportEndpoints.mode(ProtocolSettings.OpenVpn(ovpn), Transport.WebSocket.Mode.AUTO))
        assertEquals(Mode.UDP, TransportEndpoints.mode(ProtocolSettings.OpenVpn("remote x"), Transport.WebSocket.Mode.AUTO))
        assertEquals(Mode.UDP, TransportEndpoints.mode(wg, Transport.WebSocket.Mode.AUTO))
        assertEquals(Mode.TCP, TransportEndpoints.mode(wg, Transport.WebSocket.Mode.TCP))
    }

    @Test
    fun `openvpn config is pointed at the relay`() {
        val out = (TransportEndpoints.throughRelay(ProtocolSettings.OpenVpn(ovpn), 40000, Mode.TCP) as ProtocolSettings.OpenVpn).ovpnConfig
        val lines = out.lines()
        assertFalse(lines.any { it.startsWith("remote vpn") || it.startsWith("remote backup") || it == "remote-random" })
        assertFalse(lines.any { it.startsWith("proto tcp") && it != "proto tcp-client" })
        assertFalse(lines.any { it.startsWith("explicit-exit-notify") })
        assertTrue("remote not-a-directive 1" in lines, "inline blocks are kept")
        assertTrue("verify-x509-name vpn.example.com name" in lines)
        assertTrue(lines.containsAll(listOf("remote 127.0.0.1 40000", "proto tcp-client", "nobind")))
        assertEquals(TransportEndpoints.Remote("127.0.0.1", 40000, true), TransportEndpoints.openVpnRemote(out))
    }

    @Test
    fun `a relayed OpenVPN process only receives its local endpoint`() {
        val local = "remote 127.0.0.1 40000"
        val source = "$local\n--remote other.example 443\nfloat\nconfig external.ovpn\nsocks-proxy proxy.example 1080"
        assertFalse(TransportEndpoints.isLocalOpenVpnRelay(source))
        assertFalse(TransportEndpoints.isLocalOpenVpnRelay("$local\nremote other.example 1194"))
        assertFalse(TransportEndpoints.isLocalOpenVpnRelay("$local\n<connection>\nremote other 1194\n</connection>"))
        val rewritten = TransportEndpoints.openVpnThroughRelay(source, 40000, Mode.TCP)
        assertTrue(TransportEndpoints.isLocalOpenVpnRelay(rewritten))
        assertFalse("other.example" in rewritten || "proxy.example" in rewritten || "external.ovpn" in rewritten)
    }

    @Test
    fun `openvpn connection blocks are dropped`() {
        val config = "client\n<connection>\nremote a 1\nhttp-proxy p 8080\n</connection>\n<ca>\nX\n</ca>\n"
        val out = TransportEndpoints.openVpnThroughRelay(config, 5, Mode.UDP)
        assertFalse("connection" in out)
        assertFalse("http-proxy" in out)
        assertTrue("<ca>\nX\n</ca>\n" in out)
        assertTrue(out.endsWith("remote 127.0.0.1 5\nproto udp\nnobind\n"))
    }

    @Test
    fun `wireguard and ikev2 rewrites`() {
        val w = TransportEndpoints.throughRelay(wg, 1234, Mode.UDP) as ProtocolSettings.WireGuard
        assertEquals("127.0.0.1:1234", w.peers.single().endpoint)
        val i = TransportEndpoints.throughRelay(ike, 1234, Mode.UDP) as ProtocolSettings.Ikev2
        assertEquals("127.0.0.1", i.server)
        assertEquals(1234, i.port)
        assertEquals("gw.example.com", i.remoteId)
        assertFalse(i.mobike)
        val kept = TransportEndpoints.throughRelay(ike.copy(remoteId = "@gw"), 1, Mode.UDP) as ProtocolSettings.Ikev2
        assertEquals("@gw", kept.remoteId)
    }

    @Test
    fun `problems`() {
        assertNull(transportProblem(ws, wg))
        // The provisioning format preserves an explicit mode. The engine checks it before dialing.
        assertNull(transportProblem(ws.copy(mode = Transport.WebSocket.Mode.TCP), wg))
        assertNull(transportProblem(ws.copy(mode = Transport.WebSocket.Mode.TCP), ike))
        assertNull(transportProblem(ws.copy(mode = Transport.WebSocket.Mode.TCP), ProtocolSettings.OpenVpn(ovpn)))
        assertNotNull(transportProblem(ws.copy(url = "https://x"), wg))
        assertNotNull(transportProblem(ws.copy(url = "wss://"), wg))
        assertNotNull(transportProblem(ws.copy(url = "wss://x/p?q=1"), wg))
        assertNotNull(transportProblem(ws.copy(serverCertPin = "sha1:" + "a".repeat(40)), wg))
        assertNull(transportProblem(ws.copy(serverCertPin = "sha256:" + "a".repeat(64)), wg))
        assertNotNull(transportProblem(ws.copy(target = "nope"), wg))
        assertNull(transportProblem(ws.copy(target = "[fd00::1]:51820"), wg))
        assertNotNull(transportProblem(ws, ProtocolSettings.Netbird()))
    }

    @Test
    fun `a profile's secrets include the relay's credentials`() {
        val profile = Profile(
            "p", "P", Protocol.WIREGUARD, ProfileSource.USER, false,
            NetworkOptions(transport = ws.copy(credentialsRef = SecretRef("c"))), wg, java.time.Instant.EPOCH,
        )
        assertEquals(listOf(SecretRef("k"), SecretRef("c")), profile.secretRefs())
        val mapped = profile.mapSecretRefs { SecretRef(it.id + "2") }
        assertEquals(listOf(SecretRef("k2"), SecretRef("c2")), mapped.secretRefs())
        assertEquals("u" to "p:w", splitCredentials("u:p:w"))
    }

    @Test
    fun `host and port`() {
        assertEquals("h" to 1, TransportEndpoints.hostPort("h:1"))
        assertEquals("fd00::1" to 443, TransportEndpoints.hostPort("[fd00::1]:443"))
        assertNull(TransportEndpoints.hostPort("fd00::1"))
        assertNull(TransportEndpoints.hostPort("h:0"))
    }

    @Test
    fun `network options keep the transport through JSON and read old JSON`() {
        val json = Json { ignoreUnknownKeys = true }
        val options = NetworkOptions(transport = ws.copy(headers = mapOf("X-A" to "b")))
        assertEquals(options, json.decodeFromString(NetworkOptions.serializer(), json.encodeToString(NetworkOptions.serializer(), options)))
        assertNull(json.decodeFromString(NetworkOptions.serializer(), """{"mtu":1280}""").transport)
    }
}
