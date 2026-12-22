package com.pathfinder.vpn.core.model

import com.pathfinder.vpn.core.model.ProtocolSettings.Ikev2
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class VpnEditionTest {
    private val pilot = VpnEdition.ENTERPRISE_PILOT
    private val ike = Ikev2(
        server = "vpn.example", remoteId = "vpn.example",
        auth = Ikev2.Auth.Certificate(CertRef("alias")),
        ikeProposal = VpnEdition.IKE, espProposal = VpnEdition.ESP,
    )
    private val profile = Profile("1", "Test", Protocol.IKEV2, ProfileSource.MANAGED_CONFIG, true, NetworkOptions(), ike, Instant.EPOCH)

    @Test
    fun `policy can narrow but cannot widen the pilot`() {
        val policy = ManagedPolicy()
        assertEquals(policy, VpnEdition.STANDARD.restrict(policy))
        assertEquals(setOf(Protocol.IKEV2), pilot.restrict(policy).allowedProtocols)
        assertEquals(emptySet<Protocol>(), pilot.restrict(policy.copy(allowedProtocols = setOf(Protocol.OPENVPN))).allowedProtocols)
        assertEquals(false, pilot.restrict(policy).allowUserProfiles)
        assertEquals(KillSwitchMode.ON_LOCKED, pilot.restrict(policy).killSwitch)
        assertEquals(true, pilot.restrict(policy).blockOnStop)
    }

    @Test
    fun `only explicit managed certificate profiles pass the pilot`() {
        assertNull(pilot.rejection(profile))
        val rejected = listOf(
            profile.copy(locked = false),
            profile.copy(source = ProfileSource.USER),
            profile.copy(source = ProfileSource.FILE_IMPORT),
            profile.copy(protocol = Protocol.WIREGUARD),
            profile.copy(settings = ike.copy(auth = Ikev2.Auth.Psk(SecretRef("ref")))),
            profile.copy(settings = ike.copy(remoteId = null)),
            profile.copy(settings = ike.copy(ikeProposal = "${VpnEdition.IKE},default")),
            profile.copy(settings = ike.copy(espProposal = null)),
            profile.copy(settings = ike.copy(postQuantum = Ikev2.PostQuantum.REQUIRE)),
        )
        rejected.forEach {
            assertNotNull(pilot.rejection(it))
            assertNull(VpnEdition.STANDARD.rejection(it))
        }
    }

    @Test
    fun `a server identity that matches any server is not explicit`() {
        listOf("%any", " %any ", "%any6", "0.0.0.0", "::", "0::0", "*", "@*", "@@*", "dns:*", "{2}:*", "{0}:x", "{0x0}:").forEach {
            assertEquals("Set the expected IKE server identity", pilot.rejection(profile.copy(settings = ike.copy(remoteId = it))), it)
        }
        listOf("vpn.example", "@vpn.example", "192.0.2.1", "2001:db8::1", "::1", "vpn@example.org", "C=CA, CN=vpn", "{2}:vpn.example").forEach {
            assertNull(pilot.rejection(profile.copy(settings = ike.copy(remoteId = it))), it)
        }
    }
}
