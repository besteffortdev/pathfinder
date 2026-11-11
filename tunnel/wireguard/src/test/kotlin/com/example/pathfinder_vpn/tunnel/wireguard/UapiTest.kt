package com.example.pathfinder_vpn.tunnel.wireguard

import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.SecretRef
import com.example.pathfinder_vpn.tunnel.api.EngineStats
import java.net.InetAddress
import java.time.Instant
import java.util.Base64
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class UapiTest {
    private fun key(fill: Int) = Base64.getEncoder().encodeToString(ByteArray(32) { fill.toByte() })
    private fun hex(fill: Int) = "%02x".format(fill).repeat(32)

    private fun settings(vararg allowedIps: List<String>) = ProtocolSettings.WireGuard(
        privateKeyRef = SecretRef("k"),
        addresses = listOf("10.0.0.2/32"),
        peers = allowedIps.map { ProtocolSettings.WireGuard.Peer(key(2), endpoint = "192.0.2.1:51820", allowedIps = it) },
    )

    @Test
    fun `builds the wireguard-go configuration with hex keys`() {
        val uapi = buildUapi(
            privateKey = key(1),
            listenPort = 51820,
            peers = listOf(
                ResolvedPeer(key(2), key(3), "192.0.2.1:51820", listOf("0.0.0.0/0", "::/0"), 25),
                ResolvedPeer(key(4), null, "[2001:db8::1]:443", listOf("10.1.0.0/16"), null),
            ),
        )
        val expected = """
            private_key=${hex(1)}
            listen_port=51820
            replace_peers=true
            public_key=${hex(2)}
            preshared_key=${hex(3)}
            endpoint=192.0.2.1:51820
            persistent_keepalive_interval=25
            allowed_ip=0.0.0.0/0
            allowed_ip=::/0
            public_key=${hex(4)}
            endpoint=[2001:db8::1]:443
            allowed_ip=10.1.0.0/16

        """.trimIndent()
        assertEquals(expected, uapi)
    }

    @Test
    fun `splits and formats endpoints for both address families`() {
        assertEquals("vpn.example.com" to 51820, splitEndpoint("vpn.example.com:51820"))
        assertEquals("2001:db8::1" to 443, splitEndpoint("[2001:db8::1]:443"))
        assertEquals("192.0.2.1:51820", formatEndpoint(InetAddress.getByName("192.0.2.1"), 51820))
        assertEquals("[2001:db8:0:0:0:0:0:1]:443", formatEndpoint(InetAddress.getByName("2001:db8::1"), 443))
    }

    @Test
    fun `routes are the allowed IPs and only a single-peer full tunnel blocks the other family`() {
        val full = settings(listOf("0.0.0.0/0")).toTunConfig("Office")
        assertEquals(listOf("0.0.0.0/0"), full.routes)
        assertEquals(false, full.allowUnroutedFamilies)

        val split = settings(listOf("10.1.0.0/16"), listOf("10.2.0.0/16", "10.1.0.0/16")).toTunConfig("Office")
        assertEquals(listOf("10.1.0.0/16", "10.2.0.0/16"), split.routes)
        assertEquals(true, split.allowUnroutedFamilies)
    }

    @Test
    fun `statistics add up the peers and keep the latest handshake`() {
        val dump = """
            private_key=00
            public_key=01
            last_handshake_time_sec=1700000000
            rx_bytes=100
            tx_bytes=10
            public_key=02
            last_handshake_time_sec=0
            rx_bytes=5
            tx_bytes=7
        """.trimIndent()
        assertEquals(EngineStats(105, 17, Instant.ofEpochSecond(1700000000)), parseStats(dump))
        assertEquals(EngineStats(0, 0, null), parseStats(""))
    }
}
