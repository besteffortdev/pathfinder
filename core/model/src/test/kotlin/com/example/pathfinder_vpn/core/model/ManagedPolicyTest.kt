package com.example.pathfinder_vpn.core.model

import com.example.pathfinder_vpn.core.model.ConnectTarget.Group
import com.example.pathfinder_vpn.core.model.ConnectTarget.Single
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ManagedPolicyTest {
    private fun profile(id: String, protocol: Protocol = Protocol.WIREGUARD) = Profile(
        id, id, protocol, ProfileSource.USER, locked = false, NetworkOptions(),
        ProtocolSettings.OpenVpn("client"), Instant.EPOCH,
    )

    private fun group(id: String, vararg members: String) =
        FailoverGroup(id, id, members.toList(), FailoverPolicy(), ProfileSource.USER, locked = false)

    private val profiles = listOf(profile("a"), profile("b"), profile("o", Protocol.OPENVPN))
    private val groups = listOf(group("auto", "o", "b"), group("ovpn", "o"), group("empty", "gone"))

    private fun default(chosen: ConnectTarget?, policy: ManagedPolicy = ManagedPolicy(), list: List<Profile> = profiles) =
        effectiveDefaultTarget(list, groups, chosen, policy)

    @Test
    fun `unmanaged devices use the stored choice, else the first profile`() {
        assertEquals(Single("b"), default(Single("b")))
        assertEquals(Group("auto"), default(Group("auto")))
        assertEquals(Single("a"), default(Single("gone")))
        assertEquals(Single("a"), default(Group("empty")))
        assertEquals(null, default(null, list = emptyList()))
    }

    @Test
    fun `disabled profiles are never the default, and a group needs an enabled member`() {
        val list = listOf(profile("a").copy(enabled = false), profile("b"), profile("o", Protocol.OPENVPN).copy(enabled = false))
        assertEquals(Single("b"), default(Single("a"), list = list))
        assertEquals(Single("b"), default(Group("ovpn"), list = list))
        assertEquals(Group("auto"), default(Group("auto"), list = list))
    }

    @Test
    fun `a clone gets its own secret references`() {
        val settings = ProtocolSettings.WireGuard(
            privateKeyRef = SecretRef("k"),
            addresses = listOf("10.0.0.2/32"),
            peers = listOf(ProtocolSettings.WireGuard.Peer("pub", SecretRef("p"), "h:51820", listOf("0.0.0.0/0"))),
        )
        val copy = settings.mapSecretRefs { SecretRef(it.id + "2") }
        assertEquals(listOf(SecretRef("k2"), SecretRef("p2")), copy.secretRefs())
        assertEquals("Office (copy 2)", copyName("Office", listOf("Office", "Office (copy)")))
    }

    @Test
    fun `a managed default yields to the user's choice only while switching is allowed`() {
        val policy = ManagedPolicy(defaultTargetRef = "group:auto")
        assertEquals(Single("a"), default(Single("a"), policy))
        assertEquals(Group("auto"), default(null, policy))
        assertEquals(Group("auto"), default(Single("a"), policy.copy(allowProfileSwitch = false)))
        // A managed default that does not exist falls back as if unset.
        assertEquals(Single("a"), default(Single("a"), ManagedPolicy(defaultTargetRef = "profile:x", allowProfileSwitch = false)))
    }

    @Test
    fun `a target is an id or a name, with or without its kind`() {
        val named = listOf(profile("a").copy(name = "Office"), profile("b").copy(name = "Home"))
        val groups = listOf(group("auto", "a").copy(name = "Failover"), group("Home", "b").copy(name = "Other"))
        fun resolve(ref: String) = resolveTarget(ref, named, groups)
        assertEquals(Single("a"), resolve("profile:a"))
        assertEquals(Single("a"), resolve("a"))
        assertEquals(Single("a"), resolve(" office "))
        assertEquals(Single("a"), resolve("profile:OFFICE"))
        assertEquals(Group("auto"), resolve("Failover"))
        assertEquals(Group("auto"), resolve("group:failover"))
        // Ids win over names, and a kind limits the search.
        assertEquals(Group("Home"), resolve("Home"))
        assertEquals(Single("b"), resolve("profile:Home"))
        assertEquals(null, resolve("group:Office"))
        assertEquals(null, resolve("nothing"))
        assertEquals(Group("auto"), default(Single("a"), ManagedPolicy(defaultTargetRef = "auto", allowProfileSwitch = false)))
    }

    @Test
    fun `names are taken across profiles and groups, ignoring case`() {
        val named = listOf(profile("a").copy(name = "Office"))
        val groups = listOf(group("g", "a").copy(name = "Failover"))
        assertEquals(Single("a"), nameOwner(" OFFICE", named, groups))
        assertEquals(Group("g"), nameOwner("failover", named, groups))
        assertEquals(null, nameOwner("Office", named, groups, exceptProfileId = "a"))
        assertEquals(null, nameOwner("Home", named, groups))
        assertEquals("Office (copy 2)", copyName("Office", listOf("office (COPY)")))
    }

    @Test
    fun `disallowed protocols are never the default, and neither are groups with only those`() {
        val wireGuardOnly = ManagedPolicy(allowedProtocols = setOf(Protocol.WIREGUARD))
        assertEquals(Single("a"), default(Single("o"), wireGuardOnly))
        assertEquals(Group("auto"), default(Group("auto"), wireGuardOnly))
        assertEquals(Single("a"), default(Group("ovpn"), wireGuardOnly))
        assertEquals(null, default(Single("o"), wireGuardOnly, listOf(profile("o", Protocol.OPENVPN))))
        assertEquals(false, wireGuardOnly.allows(Protocol.OPENVPN))
        assertEquals(true, ManagedPolicy().allows(Protocol.OPENVPN))
    }

    @Test
    fun `targets round-trip through their keys`() {
        assertEquals(Single("p-1"), ConnectTarget.parse(Single("p-1").key))
        assertEquals(Group("g"), ConnectTarget.parse("group:g"))
        assertEquals(null, ConnectTarget.parse("group:"))
        assertEquals(null, ConnectTarget.parse("p-1"))
    }

    @Test
    fun `only a locked managed kill switch overrides the user`() {
        assertEquals(true, effectiveKillSwitch(AppSettings(killSwitch = true), ManagedPolicy()))
        assertEquals(false, effectiveKillSwitch(AppSettings(), ManagedPolicy(killSwitch = KillSwitchMode.ON)))
        assertEquals(true, effectiveKillSwitch(AppSettings(), ManagedPolicy(killSwitch = KillSwitchMode.ON_LOCKED)))
    }

    @Test
    fun `a managed block_on_stop replaces the user's switch`() {
        assertEquals(true, effectiveBlockOnStop(AppSettings(blockOnStop = true), ManagedPolicy()))
        assertEquals(false, effectiveBlockOnStop(AppSettings(blockOnStop = true), ManagedPolicy(blockOnStop = false)))
        assertEquals(true, effectiveBlockOnStop(AppSettings(), ManagedPolicy(blockOnStop = true)))
    }

    @Test
    fun `a managed app_lock replaces the user's choice, even with off`() {
        assertEquals(AppLockMode.CHANGES, effectiveAppLock(AppSettings(appLock = AppLockMode.CHANGES), ManagedPolicy()))
        assertEquals(AppLockMode.OPEN, effectiveAppLock(AppSettings(appLock = AppLockMode.CHANGES), ManagedPolicy(appLock = AppLockMode.OPEN)))
        assertEquals(AppLockMode.OFF, effectiveAppLock(AppSettings(appLock = AppLockMode.OPEN), ManagedPolicy(appLock = AppLockMode.OFF)))
    }

    @Test
    fun `hide_launcher_icon decides over the user and app_icon`() {
        val hiddenByUser = AppSettings(hideLauncherIcon = true)
        assertEquals(null, effectiveLauncherIcon(hiddenByUser, ManagedPolicy()))
        assertEquals(AppIcon.NOTES, effectiveLauncherIcon(hiddenByUser, ManagedPolicy(appIcon = AppIcon.NOTES)))
        assertEquals(AppIcon.DEFAULT, effectiveLauncherIcon(hiddenByUser, ManagedPolicy(hideLauncherIcon = false)))
        assertEquals(null, effectiveLauncherIcon(AppSettings(), ManagedPolicy(hideLauncherIcon = true)))
        assertEquals(null, effectiveLauncherIcon(AppSettings(), ManagedPolicy(appIcon = AppIcon.NOTES, hideLauncherIcon = true)))
    }

    @Test
    fun `the managed DoH switch overrides the user's and reaches the filter policy`() {
        val user = DnsFilterSettings(enabled = true, upstream = listOf("94.140.14.14"))
        assertEquals(false, filterPolicy(effectiveDnsFilter(user, ManagedPolicy()), emptyList()).blockDoh)
        assertEquals(true, filterPolicy(effectiveDnsFilter(user, ManagedPolicy(dnsBlockDoh = true)), emptyList()).usesPacketFilter)
        assertEquals(false, effectiveDnsFilter(user.copy(blockDoh = true), ManagedPolicy(dnsBlockDoh = false)).blockDoh)
        assertEquals(false, filterPolicy(user.copy(enabled = false, blockDoh = true), emptyList()).blockDoh)
    }
}
