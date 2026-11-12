package com.example.pathfinder_vpn.core.model

import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ManagedPolicyTest {
    private fun profile(id: String, protocol: Protocol = Protocol.WIREGUARD) = Profile(
        id, id, protocol, ProfileSource.USER, locked = false, NetworkOptions(),
        ProtocolSettings.OpenVpn("client"), Instant.EPOCH,
    )

    private val profiles = listOf(profile("a"), profile("b"), profile("o", Protocol.OPENVPN))

    @Test
    fun `unmanaged devices use the stored choice, else the first profile`() {
        assertEquals("b", effectiveDefaultProfileId(profiles, "b", ManagedPolicy()))
        assertEquals("a", effectiveDefaultProfileId(profiles, "gone", ManagedPolicy()))
        assertEquals(null, effectiveDefaultProfileId(emptyList(), null, ManagedPolicy()))
    }

    @Test
    fun `a managed default yields to the user's choice only while switching is allowed`() {
        val policy = ManagedPolicy(defaultProfileId = "b")
        assertEquals("a", effectiveDefaultProfileId(profiles, "a", policy))
        assertEquals("b", effectiveDefaultProfileId(profiles, null, policy))
        assertEquals("b", effectiveDefaultProfileId(profiles, "a", policy.copy(allowProfileSwitch = false)))
        // A managed default that does not exist falls back as if unset.
        assertEquals("a", effectiveDefaultProfileId(profiles, "a", ManagedPolicy(defaultProfileId = "x", allowProfileSwitch = false)))
    }

    @Test
    fun `profiles of a disallowed protocol are never the default`() {
        val wireGuardOnly = ManagedPolicy(allowedProtocols = setOf(Protocol.WIREGUARD))
        assertEquals("a", effectiveDefaultProfileId(profiles, "o", wireGuardOnly))
        assertEquals(null, effectiveDefaultProfileId(listOf(profile("o", Protocol.OPENVPN)), "o", wireGuardOnly))
        assertEquals(false, wireGuardOnly.allows(Protocol.OPENVPN))
        assertEquals(true, ManagedPolicy().allows(Protocol.OPENVPN))
    }
}
