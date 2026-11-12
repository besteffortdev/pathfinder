package com.example.pathfinder_vpn.config.parsers

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SswanParserTest {
    @Test
    fun `eap profile from the strongSwan docs`() {
        val profile = SswanParser.parse(
            """
            {
              "uuid": "559eb893-1cee-4196-8b97-67045e029e91",
              "name": "Test Profile EAP",
              "type": "ikev2-eap",
              "remote": { "addr": "10.0.2.2", "id": "vpn.strongswan.org", "cert": "AQIDBA==" },
              "local": { "eap_id": "android", "shared_secret": "pw" }
            }
            """.trimIndent(),
        ).getOrThrow()
        assertEquals("Test Profile EAP", profile.name)
        assertEquals(SswanProfile.Type.EAP, profile.type)
        assertEquals("10.0.2.2", profile.server)
        assertEquals(500, profile.port)
        assertEquals("vpn.strongswan.org", profile.remoteId)
        assertEquals("android", profile.username)
        assertEquals("pw", profile.password)
        assertEquals("-----BEGIN CERTIFICATE-----\nAQIDBA==\n-----END CERTIFICATE-----", profile.caPem)
        assertNull(profile.pkcs12)
        assertTrue(profile.warnings.isEmpty())
    }

    @Test
    fun `certificate profile with network options`() {
        val profile = SswanParser.parse(
            """
            {
              "uuid": "a061d140-d3f9-4db7-b2f8-32d6703f4618",
              "name": "Cert",
              "type": "ikev2-cert",
              "remote": { "addr": "vpn.example.com", "port": 4500 },
              "local": { "p12": "BQYH", "id": "me@example.com" },
              "dns-servers": "10.0.0.1 10.0.0.2",
              "mtu": 1380,
              "split-tunneling": { "subnets": ["10.0.0.0/8", "192.168.1.5"], "excluded": ["10.1.0.0-10.1.0.9"], "block-ipv6": true },
              "apps": ["com.example.mail"],
              "excluded-apps": ["com.example.game"]
            }
            """.trimIndent(),
        ).getOrThrow()
        assertEquals(SswanProfile.Type.CERTIFICATE, profile.type)
        assertEquals(4500, profile.port)
        assertEquals("me@example.com", profile.localId)
        assertArrayEquals(byteArrayOf(5, 6, 7), profile.pkcs12)
        assertEquals(listOf("10.0.0.1", "10.0.0.2"), profile.dnsServers)
        assertEquals(1380, profile.mtu)
        assertEquals(listOf("10.0.0.0/8", "192.168.1.5/32", "::/0"), profile.includedRoutes)
        assertEquals(emptyList<String>(), profile.excludedRoutes)
        assertTrue(profile.warnings.any { "range" in it })
        assertEquals(listOf("com.example.mail"), profile.apps)
        assertEquals(emptyList<String>(), profile.excludedApps) // only used without "apps"
        assertNull(profile.username) // not an EAP type
    }

    @Test
    fun `errors`() {
        fun error(text: String) = SswanParser.parse(text).exceptionOrNull()?.message.orEmpty()
        assertTrue("JSON" in error("not json"))
        assertTrue("BYOD" in error("""{"type":"ikev2-byod-eap","remote":{"addr":"a"}}"""))
        assertTrue("Unknown" in error("""{"type":"ikev1","remote":{"addr":"a"}}"""))
        assertTrue("remote.addr" in error("""{"type":"ikev2-eap","remote":{}}"""))
        assertTrue("port" in error("""{"type":"ikev2-eap","remote":{"addr":"a","port":70000}}"""))
        assertTrue("dns" in error("""{"type":"ikev2-eap","remote":{"addr":"a"},"dns-servers":"vpn"}"""))
    }
}
