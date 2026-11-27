package com.pathfinder.vpn.config.format

import com.pathfinder.vpn.core.model.ProfileSource
import com.pathfinder.vpn.core.model.Protocol
import com.pathfinder.vpn.core.model.ProtocolSettings
import com.pathfinder.vpn.core.model.SecretRef
import com.pathfinder.vpn.core.model.SplitTunnel
import java.time.Instant
import java.util.Base64
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KnoxVpnProfileTest {
    private val key1 = Base64.getEncoder().encodeToString(ByteArray(32) { 1 })
    private val key2 = Base64.getEncoder().encodeToString(ByteArray(32) { 2 })
    private val wireGuard =
        """"protocol":"wireguard","wireguard":{"privateKey":"$key1","addresses":["10.0.0.2/32"],"peers":[{"publicKey":"$key2","endpoint":"vpn.example.com:51820","allowedIps":["0.0.0.0/0"]}]}"""

    private fun knox(vendor: String = "{$wireGuard}", attrs: String = "", knox: String = """"uidpid_search_enabled":0""") =
        """{"KNOX_VPN_PARAMETERS":{"profile_attribute":{"profileName":"Work VPN","host":"vpn.example.com","vpn_type":"ipsec"$attrs},""" +
            """"vendor":{"PathfinderVpnConnection":$vendor},"knox":{$knox}}}"""

    private fun parse(text: String): Result<KnoxVpnProfile> {
        var n = 0
        return KnoxVpnProfiles.parse(text, ProfileSource.MANAGED_CONFIG, Instant.EPOCH) { SecretRef("s${++n}") }
    }

    private fun error(text: String) = parse(text).exceptionOrNull()?.message.orEmpty()

    @Test
    fun `the vendor object becomes a locked profile named after the Knox profile`() {
        val knox = parse(knox()).getOrThrow()
        val profile = knox.draft.profile
        assertEquals("Work VPN", profile.name)
        assertEquals(KnoxVpnProfiles.profileId("Work VPN"), profile.id)
        assertEquals(Protocol.WIREGUARD, profile.protocol)
        assertEquals(ProfileSource.MANAGED_CONFIG, profile.source)
        assertTrue(profile.locked)
        assertEquals(key1, knox.draft.secrets[(profile.settings as ProtocolSettings.WireGuard).privateKeyRef])
        assertEquals("vpn.example.com", knox.host)
        assertEquals(KnoxRouteType.SYSTEM, knox.routeType)
        assertEquals(KnoxConnectionType.KEEP_ON, knox.connectionType)
        assertFalse(knox.packetMetadata)
        assertFalse(knox.chaining)
        assertEquals(emptyList<String>(), knox.warnings)
    }

    @Test
    fun `ids are stable, valid and ignore surrounding spaces`() {
        val id = KnoxVpnProfiles.profileId("Work VPN")
        assertEquals(id, KnoxVpnProfiles.profileId("  Work VPN "))
        assertTrue(Regex("knox-[0-9a-f]{16}").matches(id))
        assertTrue(ID.matches(id))
        assertFalse(id == KnoxVpnProfiles.profileId("work vpn"))
    }

    @Test
    fun `knox flags are read from numbers or numeric strings`() {
        val knox = parse(knox(attrs = ""","vpn_route_type":"1"""", knox = """"uidpid_search_enabled":1,"chaining_enabled":"1","ConnectionType":"ondemand"""")).getOrThrow()
        assertEquals(KnoxRouteType.PER_APP, knox.routeType)
        assertTrue(knox.packetMetadata)
        assertTrue(knox.chaining)
        assertEquals(KnoxConnectionType.ON_DEMAND, knox.connectionType)
    }

    @Test
    fun `a per-app profile drops its own app list, since Knox chooses the apps`() {
        val vendor = """{$wireGuard,"network":{"splitTunnel":{"appMode":"exclude","packages":["com.example.app"]}}}"""
        val knox = parse(knox(vendor, attrs = ""","vpn_route_type":1""")).getOrThrow()
        assertEquals(SplitTunnel.AppMode.ALL, knox.draft.profile.network.splitTunnel.appMode)
        assertEquals(emptyList<String>(), knox.draft.profile.network.splitTunnel.packages)
        assertTrue(knox.warnings.any { "Knox chooses the apps" in it })

        val system = parse(knox(vendor)).getOrThrow()
        assertEquals(listOf("com.example.app"), system.draft.profile.network.splitTunnel.packages)
    }

    @Test
    fun `an id or name in the vendor object is replaced with a warning`() {
        val knox = parse(knox("""{"id":"other","name":"Other",$wireGuard}""")).getOrThrow()
        assertEquals("Work VPN", knox.draft.profile.name)
        assertTrue(knox.warnings.single().contains("ignored"))
    }

    @Test
    fun `mesh profiles are refused`() {
        assertTrue("NetBird" in error(knox("""{"protocol":"netbird"}""")))
    }

    @Test
    fun `missing or malformed parts say what is wrong`() {
        assertTrue("expected a JSON object" in error("[1]"))
        assertTrue("expected a JSON object" in error("not json"))
        assertTrue("KNOX_VPN_PARAMETERS" in error("{}"))
        assertTrue("PathfinderVpnConnection" in error("""{"KNOX_VPN_PARAMETERS":{"profile_attribute":{"profileName":"a"},"vendor":{}}}"""))
        assertTrue("profileName" in error(knox().replace("Work VPN", " ")))
        assertTrue("vpn_route_type" in error(knox(attrs = ""","vpn_route_type":2""")))
        assertTrue("must be a number" in error(knox(knox = """"uidpid_search_enabled":"yes"""")))
        assertTrue("ConnectionType" in error(knox(knox = """"ConnectionType":"always"""")))
        assertTrue("must be a JSON object" in error(knox("\"text\"")))
        // The provisioning parser's own message reaches the admin.
        assertTrue("PathfinderVpnConnection" in error(knox("""{"protocol":"wireguard"}""")))
    }
}
