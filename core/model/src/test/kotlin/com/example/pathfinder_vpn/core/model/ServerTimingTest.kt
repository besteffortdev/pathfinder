package com.example.pathfinder_vpn.core.model

import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ServerTimingTest {
    private val psk = ProtocolSettings.Ikev2.Auth.Psk(SecretRef("p"))
    private fun profile(settings: ProtocolSettings, protocol: Protocol, network: NetworkOptions = NetworkOptions()) =
        Profile("p", "P", protocol, ProfileSource.USER, false, network, settings, Instant.EPOCH)

    private fun wg(endpoint: String) = ProtocolSettings.WireGuard(
        SecretRef("k"), listOf("10.0.0.2/32"),
        peers = listOf(ProtocolSettings.WireGuard.Peer("pub", endpoint = endpoint, allowedIps = listOf("0.0.0.0/0"))),
    )

    @Test
    fun `each protocol's server`() {
        assertEquals(TimedEndpoint("vpn.example.com", 51820, false), profile(wg("vpn.example.com:51820"), Protocol.WIREGUARD).timedEndpoint())
        assertEquals(TimedEndpoint("fd00::1", 443, false), profile(wg("[fd00::1]:443"), Protocol.WIREGUARD).timedEndpoint())
        assertEquals(
            TimedEndpoint("gw.example.com", 443, true),
            profile(ProtocolSettings.OpenVpn("client\nremote gw.example.com 443 tcp\n"), Protocol.OPENVPN).timedEndpoint(),
        )
        assertEquals(TimedEndpoint("192.168.30.1", 500, false), profile(ProtocolSettings.Ikev2(server = "192.168.30.1", auth = psk), Protocol.IKEV2).timedEndpoint())
        assertEquals(
            TimedEndpoint("ssl.example.com", 8443, true),
            profile(ProtocolSettings.SslVpn(ProtocolSettings.SslVpn.Flavor.entries.first(), "https://ssl.example.com:8443/group"), Protocol.SSL_VPN).timedEndpoint(),
        )
        assertNull(profile(ProtocolSettings.Netbird(), Protocol.NETBIRD).timedEndpoint())
        assertNull(profile(wg(""), Protocol.WIREGUARD).timedEndpoint())
    }

    @Test
    fun `through a relay the relay is timed`() {
        val relayed = NetworkOptions(transport = Transport.WebSocket(url = "wss://wss.example.net/secret"))
        assertEquals(TimedEndpoint("wss.example.net", 443, true), profile(ProtocolSettings.Ikev2(server = "10.0.0.1", auth = psk), Protocol.IKEV2, relayed).timedEndpoint())
        val plain = NetworkOptions(transport = Transport.WebSocket(url = "ws://relay:8080"))
        assertEquals(TimedEndpoint("relay", 8080, true), profile(wg("h:1"), Protocol.WIREGUARD, plain).timedEndpoint())
    }
}
