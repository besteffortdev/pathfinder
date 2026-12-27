package com.pathfinder.vpn.config.importer

import com.pathfinder.vpn.core.database.FailoverGroupRepository
import com.pathfinder.vpn.core.database.FirewallRuleRepository
import com.pathfinder.vpn.core.database.ImportHistoryRepository
import com.pathfinder.vpn.core.database.ProfileRepository
import com.pathfinder.vpn.core.model.ConnectTarget
import com.pathfinder.vpn.core.model.DnsFilterSettings
import com.pathfinder.vpn.core.model.FailoverGroup
import com.pathfinder.vpn.core.model.FirewallRule
import com.pathfinder.vpn.core.model.FailoverPolicy
import com.pathfinder.vpn.core.model.ImportRecord
import com.pathfinder.vpn.core.model.ImportStatus
import com.pathfinder.vpn.core.model.NetworkOptions
import com.pathfinder.vpn.core.model.Profile
import com.pathfinder.vpn.core.model.ProfileSource
import com.pathfinder.vpn.core.model.Protocol
import com.pathfinder.vpn.core.model.ProtocolSettings
import com.pathfinder.vpn.core.model.SecretRef
import com.pathfinder.vpn.core.model.TunnelState
import com.pathfinder.vpn.core.secrets.SecretStore
import com.pathfinder.vpn.tunnel.api.EngineRegistry
import com.pathfinder.vpn.tunnel.api.EngineState
import com.pathfinder.vpn.tunnel.api.EngineStats
import com.pathfinder.vpn.tunnel.api.TunFdProvider
import com.pathfinder.vpn.tunnel.api.TunnelEngine
import com.pathfinder.vpn.tunnel.orchestrator.ConnectionManager
import com.pathfinder.vpn.tunnel.orchestrator.DefaultTargetSource
import com.pathfinder.vpn.tunnel.orchestrator.TunnelPolicy
import java.time.Instant
import java.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ImportPipelineTest {
    private val profiles = FakeProfiles()
    private val history = FakeHistory()
    private val secrets = FakeSecrets()
    private val connection = FakeConnection()
    private val groups = FakeGroups()
    private var defaultTarget: ConnectTarget? = null
    private var killSwitch: Boolean? = null
    private val settingsStore = object : ImportSettingsStore {
        override suspend fun setDefaultTarget(target: ConnectTarget) { defaultTarget = target }
        override suspend fun setKillSwitch(enabled: Boolean) { killSwitch = enabled }
        override suspend fun setDnsFilter(settings: DnsFilterSettings) { dnsFilter = settings }
        override suspend fun setFirewallBlockByDefault(block: Boolean) { blockByDefault = block }
    }
    private var dnsFilter: DnsFilterSettings? = null
    private var blockByDefault: Boolean? = null
    private val rules = FakeRules()
    private val wireGuardOnly = EngineRegistry(mapOf(Protocol.WIREGUARD to StubEngine))
    private var allowed: Set<Protocol> = Protocol.entries.toSet()
    private var policy = TunnelPolicy()
    private val defaults = object : DefaultTargetSource {
        override suspend fun defaultTarget() = this@ImportPipelineTest.defaultTarget
        override val changes = emptyFlow<Unit>()
    }
    private val pipeline = ImportPipeline(profiles, groups, rules, history, secrets, settingsStore, { it in allowed }, connection, wireGuardOnly, defaults, { policy })

    private fun key(fill: Int) = Base64.getEncoder().encodeToString(ByteArray(32) { fill.toByte() })

    private fun wireGuard(id: String, endpoint: String = "vpn.example.com:51820", privateKey: String = key(1)) =
        """{"id":"$id","name":"$id","protocol":"wireguard","wireguard":{"privateKey":"$privateKey","addresses":["10.0.0.2/32"],"peers":[{"publicKey":"${key(2)}","endpoint":"$endpoint","allowedIps":["0.0.0.0/0"]}]}}"""

    private fun file(vararg profiles: String, mode: String = "merge", settings: String = "{}", groups: String = "[]") =
        """{"format":"vpn-provisioning","version":1,"encryption":{"alg":"none"},"payload":{"mode":"$mode","profiles":[${profiles.joinToString()}],"failoverGroups":$groups,"settings":$settings}}"""
            .toByteArray()

    private fun userProfile(id: String) = Profile(
        id, "Mine", Protocol.WIREGUARD, ProfileSource.USER, locked = false, NetworkOptions(),
        ProtocolSettings.WireGuard(SecretRef("user-key"), listOf("10.9.0.2/32"), peers = emptyList()), Instant.EPOCH,
    )

    @Test
    fun `imports failover groups with the same precedence, and replace removes them`() = runTest {
        groups.all["mine"] = FailoverGroup("mine", "Mine", listOf("wg1"), FailoverPolicy(), ProfileSource.USER, locked = false)
        val groupsJson = """[{"id":"auto","name":"Auto","profiles":["wg1","later"]},{"id":"mine","name":"Taken","profiles":["wg1"]}]"""
        val first = pipeline.import(
            "a.vpnconf.json",
            file(wireGuard("wg1"), groups = groupsJson, settings = """{"defaultConnectTarget":"group:auto","killSwitch":true}"""),
        )

        assertEquals(ImportStatus.PARTIAL, first.status)
        assertEquals(1, first.groupsChanged)
        assertEquals(listOf("Failover group 'mine': this id belongs to a group created on this device, so it was not changed"), first.errors)
        assertTrue("Failover group 'auto': there is no profile 'later' yet" in first.warnings)
        assertEquals(listOf("wg1", "later"), groups.all.getValue("auto").profileIds)
        assertEquals("Mine", groups.all.getValue("mine").name)
        assertEquals(ConnectTarget.Group("auto"), defaultTarget)
        assertEquals(true, killSwitch)

        connection.state.value = TunnelState.Connected("wg1", Instant.EPOCH, "auto")
        val second = pipeline.import("b.vpnconf.json", file(wireGuard("wg1"), mode = "replace"))
        assertEquals(1, second.groupsRemoved)
        assertEquals(setOf("mine"), groups.all.keys)
        assertEquals(1, connection.disconnects)
    }

    @Test
    fun `imports profiles, stores their secrets and records the import`() = runTest {
        val record = pipeline.import("a.vpnconf.json", file(wireGuard("wg1"), wireGuard("wg2"), settings = """{"defaultConnectTarget":"profile:wg2"}"""))

        assertEquals(ImportStatus.SUCCESS, record.status)
        assertEquals(2, record.profilesImported)
        assertEquals(setOf("wg1", "wg2"), profiles.all.keys)
        assertTrue(profiles.all.values.all { it.source == ProfileSource.FILE_IMPORT && it.locked })
        val keyRef = (profiles.all.getValue("wg1").settings as ProtocolSettings.WireGuard).privateKeyRef
        assertEquals(key(1), secrets.values[keyRef])
        assertEquals(ConnectTarget.Single("wg2"), defaultTarget)
        assertEquals(listOf(record), history.records)
    }

    @Test
    fun `the same file twice is a duplicate and changes nothing`() = runTest {
        val bytes = file(wireGuard("wg1"))
        pipeline.import("a.vpnconf.json", bytes)
        val stored = profiles.all.toMap()
        val secretCount = secrets.values.size

        val again = pipeline.import("a.vpnconf.json", bytes)

        assertEquals(ImportStatus.DUPLICATE, again.status)
        assertEquals(stored, profiles.all)
        assertEquals(secretCount, secrets.values.size)
    }

    @Test
    fun `profiles created on the device are never touched`() = runTest {
        profiles.all["mine"] = userProfile("mine")

        val record = pipeline.import("a.vpnconf.json", file(wireGuard("mine"), wireGuard("wg1"), mode = "replace"))

        assertEquals(ImportStatus.PARTIAL, record.status)
        assertTrue(record.errors.single().startsWith("Profile 'mine': this id belongs to a profile created on this device"))
        assertEquals(ProfileSource.USER, profiles.all.getValue("mine").source)
        assertEquals(setOf("mine", "wg1"), profiles.all.keys)
    }

    @Test
    fun `replace removes imported profiles the file no longer lists, with their secrets`() = runTest {
        pipeline.import("1.vpnconf.json", file(wireGuard("wg1"), wireGuard("wg2")))
        val wg2Key = (profiles.all.getValue("wg2").settings as ProtocolSettings.WireGuard).privateKeyRef
        profiles.all["mine"] = userProfile("mine")

        val record = pipeline.import("2.vpnconf.json", file(wireGuard("wg1"), mode = "replace"))

        assertEquals(1, record.profilesRemoved)
        assertEquals(1, record.profilesUnchanged)
        assertEquals(setOf("wg1", "mine"), profiles.all.keys)
        assertEquals(null, secrets.values[wg2Key])
    }

    @Test
    fun `a changed active profile reconnects, an unchanged one does not`() = runTest {
        pipeline.import("1.vpnconf.json", file(wireGuard("wg1"), wireGuard("wg2")))
        val oldKeyRef = (profiles.all.getValue("wg1").settings as ProtocolSettings.WireGuard).privateKeyRef
        connection.state.value = TunnelState.Connected("wg1", Instant.EPOCH, groupId = null)

        // Same content in a different file (different hash): nothing to do.
        pipeline.import("2.vpnconf.json", file(wireGuard("wg2"), wireGuard("wg1")))
        assertEquals(emptyList<ConnectTarget>(), connection.connects)

        val record = pipeline.import("3.vpnconf.json", file(wireGuard("wg1", privateKey = key(9))))
        assertEquals(1, record.profilesImported)
        assertEquals(listOf<ConnectTarget>(ConnectTarget.Single("wg1")), connection.connects)
        assertEquals(null, secrets.values[oldKeyRef])
    }

    @Test
    fun `removing the active profile disconnects`() = runTest {
        pipeline.import("1.vpnconf.json", file(wireGuard("wg1"), wireGuard("wg2")))
        connection.state.value = TunnelState.Connected("wg2", Instant.EPOCH, groupId = null)

        pipeline.import("2.vpnconf.json", file(wireGuard("wg1"), mode = "replace"))

        assertEquals(1, connection.disconnects)
    }

    @Test
    fun `with always reconnect, replacing the active profile connects the new default`() = runTest {
        policy = TunnelPolicy(alwaysReconnect = true)
        val source = ProfileSource.MANAGED_CONFIG
        pipeline.import("1", file(wireGuard("old")), source)
        connection.state.value = TunnelState.Connecting("old", 3, groupId = null, lastError = "no answer")

        pipeline.import("2", file(wireGuard("new"), settings = """{"defaultConnectTarget":"new"}"""), source)
        assertEquals(0, connection.disconnects)
        assertEquals(1, connection.defaultConnects)

        // Nothing left to connect to: the session ends.
        connection.state.value = TunnelState.Connected("new", Instant.EPOCH, groupId = null)
        defaultTarget = null
        pipeline.removeAll(source, "Managed configuration")
        assertEquals(1, connection.disconnects)
        assertEquals(1, connection.defaultConnects)
    }

    @Test
    fun `with always reconnect, removing the active group connects the default that remains`() = runTest {
        policy = TunnelPolicy(alwaysReconnect = true)
        pipeline.import("1", file(wireGuard("wg1"), groups = """[{"id":"auto","name":"Auto","profiles":["wg1"]}]"""))
        connection.state.value = TunnelState.Connected("wg1", Instant.EPOCH, "auto")
        defaultTarget = ConnectTarget.Single("wg1")

        pipeline.import("2", file(wireGuard("wg1"), mode = "replace"))
        assertEquals(0, connection.disconnects)
        assertEquals(1, connection.defaultConnects)
    }

    @Test
    fun `profiles without an engine import with a warning, and a broken file fails`() = runTest {
        val ovpn = """{"id":"o","name":"o","protocol":"openvpn","openvpn":{"config":"client\ndev tun\nremote h\nremote-cert-tls server\nauth-user-pass","username":"u","password":"p"}}"""
        val record = pipeline.import("a.vpnconf.json", file(ovpn))
        assertEquals(ImportStatus.SUCCESS, record.status)
        assertEquals(listOf("OpenVPN profiles were saved but cannot connect yet: this version has no OpenVPN engine"), record.warnings)

        val broken = pipeline.import("b.vpnconf.json", "{".toByteArray())
        assertEquals(ImportStatus.FAILED, broken.status)
        assertTrue(broken.errors.single().startsWith("Not valid JSON"))
    }

    @Test
    fun `credentials the user entered for a provisioned profile survive imports`() = runTest {
        fun ovpn(remote: String) = """{"id":"o","name":"o","protocol":"openvpn","openvpn":{"config":"client\ndev tun\nremote $remote\nremote-cert-tls server\nauth-user-pass"}}"""
        pipeline.import("Managed configuration", file(ovpn("a")), ProfileSource.MANAGED_CONFIG)
        val provisioned = profiles.all.getValue("o")
        val user = SecretRef("u")
        val pass = SecretRef("p")
        secrets.values[user] = "jdoe"
        secrets.values[pass] = "pw"
        profiles.upsert(provisioned.copy(settings = (provisioned.settings as ProtocolSettings.OpenVpn).copy(usernameRef = user, passwordRef = pass)))

        pipeline.import("Managed configuration", file(ovpn("a")), ProfileSource.MANAGED_CONFIG)
        pipeline.import("Managed configuration", file(ovpn("b")), ProfileSource.MANAGED_CONFIG)

        val settings = profiles.all.getValue("o").settings as ProtocolSettings.OpenVpn
        assertTrue("remote b" in settings.ovpnConfig)
        assertEquals(user to pass, settings.usernameRef to settings.passwordRef)
        assertEquals("jdoe", secrets.values[user])
        assertEquals("pw", secrets.values[pass])
    }

    @Test
    fun `a file imported again after another one is applied again`() = runTest {
        val a = file(wireGuard("wg1"), mode = "replace")
        pipeline.import("a.vpnconf.json", a)
        pipeline.import("b.vpnconf.json", file(wireGuard("wg2"), mode = "replace"))

        val again = pipeline.import("a.vpnconf.json", a)

        assertEquals(ImportStatus.SUCCESS, again.status)
        assertEquals(setOf("wg1"), profiles.all.keys)
    }

    @Test
    fun `a managed payload is the desired state, locked, and outranks file imports`() = runTest {
        pipeline.import("a.vpnconf.json", file(wireGuard("shared"), wireGuard("file-only")))
        val managedFile = file(wireGuard("shared", endpoint = "managed.example.com:51820"), wireGuard("m1"))

        val record = pipeline.import("Managed configuration", managedFile, ProfileSource.MANAGED_CONFIG)

        assertEquals(ImportStatus.SUCCESS, record.status)
        assertEquals(ProfileSource.MANAGED_CONFIG, profiles.all.getValue("shared").source)
        assertTrue(profiles.all.values.filter { it.source == ProfileSource.MANAGED_CONFIG }.all { it.locked })
        assertEquals(ProfileSource.FILE_IMPORT, profiles.all.getValue("file-only").source)

        // A file can no longer change the managed profile.
        val fromFile = pipeline.import("c.vpnconf.json", file(wireGuard("shared", endpoint = "file.example.com:51820")))
        assertTrue(fromFile.errors.single().contains("managed configuration, which takes precedence"))
        val peer = (profiles.all.getValue("shared").settings as ProtocolSettings.WireGuard).peers.single()
        assertEquals("managed.example.com:51820", peer.endpoint)

        // Managed payloads always replace, even when the file says merge.
        pipeline.import("Managed configuration", file(wireGuard("m1")), ProfileSource.MANAGED_CONFIG)
        assertEquals(setOf("file-only", "m1"), profiles.all.keys)

        val cleared = pipeline.removeAll(ProfileSource.MANAGED_CONFIG, "Managed configuration")
        assertEquals(1, cleared?.profilesRemoved)
        assertEquals(setOf("file-only"), profiles.all.keys)
        assertEquals(null, pipeline.removeAll(ProfileSource.MANAGED_CONFIG, "Managed configuration"))
    }

    @Test
    fun `protocols the policy disallows are not imported`() = runTest {
        allowed = setOf(Protocol.OPENVPN)

        val record = pipeline.import("a.vpnconf.json", file(wireGuard("wg1")))

        assertEquals(ImportStatus.FAILED, record.status)
        assertEquals(listOf("Profile 'wg1': WireGuard is not allowed by your organization"), record.errors)
        assertEquals(emptySet<String>(), profiles.all.keys)
    }

    @Test
    fun `firewall rules replace their source's rules, and the DNS filter sets the user's`() = runTest {
        rules.all["mine"] = FirewallRule("mine", action = FirewallRule.Action.BLOCK, destination = "x.example")
        fun withRules(rules: String, extra: String = "") =
            """{"format":"vpn-provisioning","version":1,"encryption":{"alg":"none"},"payload":{"firewallRules":$rules$extra}}""".toByteArray()

        val first = pipeline.import(
            "a.vpnconf.json",
            withRules("""[{"id":"r1","action":"block","destination":"ads.example"},{"id":"r2","action":"allow","ports":"443"}]""", ""","dnsFilter":{"upstream":["1.1.1.2"]},"firewallDefault":"block""""),
        )
        assertEquals(ImportStatus.SUCCESS, first.status)
        assertEquals(setOf("mine", "r1", "r2"), rules.all.keys)
        assertEquals(ProfileSource.FILE_IMPORT, rules.all.getValue("r1").source)
        assertEquals(DnsFilterSettings(enabled = true, upstream = listOf("1.1.1.2")), dnsFilter)
        assertEquals(true, blockByDefault)

        pipeline.import("b.vpnconf.json", withRules("""[{"id":"r2","action":"block"}]"""))
        assertEquals(setOf("mine", "r2"), rules.all.keys)

        // A managed payload without rules removes the managed ones only.
        pipeline.import("Managed configuration", withRules("""[{"id":"m","action":"block"}]"""), ProfileSource.MANAGED_CONFIG)
        assertEquals(setOf("mine", "r2", "m"), rules.all.keys)
        pipeline.import("Managed configuration", file(wireGuard("m1")), ProfileSource.MANAGED_CONFIG)
        assertEquals(setOf("mine", "r2"), rules.all.keys)
    }

    @Test
    fun `a name kept by a stored profile or group wins, and the default may be a name`() = runTest {
        val ignored = mutableListOf<IgnoredNames>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { pipeline.ignoredNames.collect { ignored += it } }
        profiles.all["mine"] = userProfile("mine") // called "Mine"
        groups.all["g"] = FailoverGroup("g", "Office", listOf("mine"), FailoverPolicy(), ProfileSource.USER, locked = false)
        fun named(id: String, name: String) = wireGuard(id).replace(""""name":"$id"""", """"name":"$name"""")

        val record = pipeline.import(
            "a.vpnconf.json",
            file(
                named("wg1", " MINE"), named("wg2", "office"), named("wg3", "Paris"),
                groups = """[{"id":"auto","name":"mine","profiles":["wg3"]},{"id":"fast","name":"Fast","profiles":["wg3"]}]""",
                settings = """{"defaultConnectTarget":"paris"}""",
            ),
        )

        assertEquals(ImportStatus.PARTIAL, record.status)
        assertEquals(setOf("mine", "wg3"), profiles.all.keys)
        assertEquals(setOf("g", "fast"), groups.all.keys)
        assertEquals(
            listOf(
                // The file's own " MINE" comes first, so the parser already left the group out.
                "Failover group 'auto': an earlier profile or group in this file is also called 'mine', so this one was ignored",
                "Profile 'wg1': a profile called 'MINE' already exists, so this one was ignored",
                "Profile 'wg2': a failover group called 'office' already exists, so this one was ignored",
            ),
            record.errors,
        )
        assertEquals(ConnectTarget.Single("wg3"), defaultTarget)
        assertEquals(listOf(IgnoredNames("a.vpnconf.json", ProfileSource.FILE_IMPORT, listOf("mine", "MINE", "office"))), ignored)

        // Importing the same profile again is not a clash with itself, and a group id still resolves.
        val again = pipeline.import("b.vpnconf.json", file(named("wg3", "paris"), settings = """{"defaultConnectTarget":"group:Fast"}"""))
        assertEquals(ImportStatus.SUCCESS, again.status)
        assertEquals(ConnectTarget.Group("fast"), defaultTarget)
        assertEquals(1, ignored.size)
    }

    private class FakeRules : FirewallRuleRepository {
        val all = linkedMapOf<String, FirewallRule>()
        override fun observeAll() = MutableStateFlow(all.values.toList())
        override suspend fun upsert(rule: FirewallRule) { all[rule.id] = rule }
        override suspend fun delete(id: String) { all.remove(id) }
        override suspend fun replaceSource(source: ProfileSource, rules: List<FirewallRule>): Int {
            val gone = all.values.filter { it.source == source }.map { it.id }
            gone.forEach { all.remove(it) }
            rules.forEach { all[it.id] = it.copy(source = source) }
            return gone.size + rules.size
        }
    }

    private class FakeGroups : FailoverGroupRepository {
        val all = linkedMapOf<String, FailoverGroup>()
        override fun observeAll() = MutableStateFlow(all.values.toList())
        override suspend fun get(id: String) = all[id]
        override suspend fun upsert(group: FailoverGroup) { all[group.id] = group }
        override suspend fun delete(id: String) { all.remove(id) }
        override suspend fun applyImport(upsert: List<FailoverGroup>, delete: List<String>) {
            delete.forEach { all.remove(it) }
            upsert.forEach { all[it.id] = it }
        }
    }

    private class FakeProfiles : ProfileRepository {
        val all = linkedMapOf<String, Profile>()
        private val flow = MutableStateFlow(0)
        override fun observeAll() = flow.map { all.values.toList() }
        override suspend fun get(id: String) = all[id]
        override suspend fun upsert(profile: Profile) { all[profile.id] = profile }
        override suspend fun delete(id: String) { all.remove(id) }
        override suspend fun applyImport(upsert: List<Profile>, delete: List<String>) {
            delete.forEach(all::remove)
            upsert.forEach { all[it.id] = it }
        }
    }

    private class FakeHistory : ImportHistoryRepository {
        val records = mutableListOf<ImportRecord>()
        override fun observeRecent() = MutableStateFlow(records.toList())
        override suspend fun lastImportedSha(source: ProfileSource) =
            records.lastOrNull { it.source == source && it.status in setOf(ImportStatus.SUCCESS, ImportStatus.PARTIAL) }?.sha256
        override suspend fun add(record: ImportRecord) = record.copy(id = records.size + 1L).also { records += it }
    }

    private class FakeSecrets : SecretStore {
        val values = mutableMapOf<SecretRef, String>()
        override suspend fun put(ref: SecretRef, value: String) { values[ref] = value }
        override suspend fun get(ref: SecretRef) = values[ref]
        override suspend fun delete(ref: SecretRef) { values.remove(ref) }
    }

    private class FakeConnection : ConnectionManager {
        override val state = MutableStateFlow<TunnelState>(TunnelState.Disconnected)
        val connects = mutableListOf<ConnectTarget>()
        var disconnects = 0
        override fun connect(target: ConnectTarget) { connects += target }
        var defaultConnects = 0
        override fun connectDefault() { defaultConnects++ }
        override fun disconnect() { disconnects++ }
    }

    private object StubEngine : TunnelEngine {
        override val protocol = Protocol.WIREGUARD
        override val state = MutableStateFlow<EngineState>(EngineState.Idle)
        override suspend fun start(profile: Profile, tun: TunFdProvider) = Result.success(Unit)
        override suspend fun stop() = Unit
        override suspend fun statistics(): EngineStats? = null
    }

    @Test
    fun `newly allowed protocols import the same managed payload again`() = runTest {
        val ovpn = """{"id":"o","name":"o","protocol":"openvpn","openvpn":{"config":"client\ndev tun\nremote h\nremote-cert-tls server\nauth-user-pass","username":"u","password":"p"}}"""
        val payload = file(wireGuard("wg1"), ovpn)
        suspend fun deliver() = pipeline.import(
            "Managed configuration", payload, ProfileSource.MANAGED_CONFIG, recordDuplicate = false, conditions = allowed.joinToString(),
        )

        allowed = setOf(Protocol.WIREGUARD)
        assertEquals(ImportStatus.PARTIAL, deliver().status)
        assertEquals(ImportStatus.DUPLICATE, deliver().status)
        assertEquals(setOf("wg1"), profiles.all.keys)

        allowed = setOf(Protocol.WIREGUARD, Protocol.OPENVPN)
        val again = deliver()
        assertEquals(ImportStatus.SUCCESS to emptyList<String>(), again.status to again.errors)
        assertEquals(setOf("wg1", "o"), profiles.all.keys)
    }

    @Test
    fun `a group that is failing over restarts when any member changes, and ends when it is removed`() = runTest {
        val groupsJson = """[{"id":"auto","name":"Auto","profiles":["wg1","wg2","wg3"]}]"""
        pipeline.import("1", file(wireGuard("wg1"), wireGuard("wg2"), wireGuard("wg3"), groups = groupsJson))
        connection.state.value = TunnelState.FailingOver("wg1", "wg2", "lost", "auto")

        pipeline.import("2", file(wireGuard("wg3", privateKey = key(9))))
        assertEquals(listOf<ConnectTarget>(ConnectTarget.Group("auto")), connection.connects)

        // Connected through another member: that one's change can wait.
        connection.state.value = TunnelState.Connected("wg2", Instant.EPOCH, "auto")
        pipeline.import("3", file(wireGuard("wg3", privateKey = key(8))))
        assertEquals(1, connection.connects.size)

        connection.state.value = TunnelState.FailingOver("wg2", "wg3", "lost", "auto")
        pipeline.import("4", file(wireGuard("wg1"), wireGuard("wg2"), wireGuard("wg3", privateKey = key(8)), mode = "replace"))
        assertEquals(1, connection.disconnects)
    }
}
