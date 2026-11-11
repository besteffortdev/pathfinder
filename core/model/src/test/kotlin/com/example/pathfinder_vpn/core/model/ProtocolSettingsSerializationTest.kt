package com.example.pathfinder_vpn.core.model

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProtocolSettingsSerializationTest {
    private fun roundTrip(settings: ProtocolSettings): String {
        val json = Json.encodeToString(ProtocolSettings.serializer(), settings)
        assertEquals(settings, Json.decodeFromString(ProtocolSettings.serializer(), json))
        return json
    }

    @Test
    fun `ikev2 settings survive a round trip with stable discriminators`() {
        val json = roundTrip(
            ProtocolSettings.Ikev2(
                server = "ikev2.example.com",
                auth = ProtocolSettings.Ikev2.Auth.EapMschapv2("jdoe", SecretRef("secret-1")),
            ),
        )
        assertTrue("\"type\":\"ikev2\"" in json, json)
        assertTrue("\"type\":\"eap-mschapv2\"" in json, json)
    }

    @Test
    fun `wireguard settings survive a round trip`() {
        roundTrip(
            ProtocolSettings.WireGuard(
                privateKeyRef = SecretRef("key-1"),
                addresses = listOf("10.8.0.2/32"),
                peers = listOf(
                    ProtocolSettings.WireGuard.Peer(
                        publicKey = "pub",
                        endpoint = "vpn1.example.com:51820",
                        allowedIps = listOf("0.0.0.0/0", "::/0"),
                    ),
                ),
            ),
        )
    }
}
