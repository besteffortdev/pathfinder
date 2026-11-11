package com.example.pathfinder_vpn.config.importer

import com.example.pathfinder_vpn.core.database.ImportHistoryRepository
import com.example.pathfinder_vpn.core.database.ProfileRepository
import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.ImportRecord
import com.example.pathfinder_vpn.core.model.ImportStatus
import com.example.pathfinder_vpn.core.model.NetworkOptions
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.ProfileSource
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.SecretRef
import com.example.pathfinder_vpn.core.model.TunnelState
import com.example.pathfinder_vpn.core.secrets.SecretStore
import com.example.pathfinder_vpn.tunnel.api.EngineRegistry
import com.example.pathfinder_vpn.tunnel.api.EngineState
import com.example.pathfinder_vpn.tunnel.api.EngineStats
import com.example.pathfinder_vpn.tunnel.api.TunFdProvider
import com.example.pathfinder_vpn.tunnel.api.TunnelEngine
import com.example.pathfinder_vpn.tunnel.orchestrator.ConnectionManager
import java.time.Instant
import java.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ImportPipelineTest {
    private val profiles = FakeProfiles()
    private val history = FakeHistory()
    private val secrets = FakeSecrets()
    private val connection = FakeConnection()
    private var defaultProfile: String? = null
    private val wireGuardOnly = EngineRegistry(mapOf(Protocol.WIREGUARD to StubEngine))
    private val pipeline = ImportPipeline(profiles, history, secrets, { defaultProfile = it }, connection, wireGuardOnly)

    private fun key(fill: Int) = Base64.getEncoder().encodeToString(ByteArray(32) { fill.toByte() })

    private fun wireGuard(id: String, endpoint: String = "vpn.example.com:51820", privateKey: String = key(1)) =
        """{"id":"$id","name":"$id","protocol":"wireguard","wireguard":{"privateKey":"$privateKey","addresses":["10.0.0.2/32"],"peers":[{"publicKey":"${key(2)}","endpoint":"$endpoint","allowedIps":["0.0.0.0/0"]}]}}"""

    private fun file(vararg profiles: String, mode: String = "merge", settings: String = "{}") =
        """{"format":"vpn-provisioning","version":1,"encryption":{"alg":"none"},"payload":{"mode":"$mode","profiles":[${profiles.joinToString()}],"settings":$settings}}"""
            .toByteArray()

    private fun userProfile(id: String) = Profile(
        id, "Mine", Protocol.WIREGUARD, ProfileSource.USER, locked = false, NetworkOptions(),
        ProtocolSettings.WireGuard(SecretRef("user-key"), listOf("10.9.0.2/32"), peers = emptyList()), Instant.EPOCH,
    )

    @Test
    fun `imports profiles, stores their secrets and records the import`() = runTest {
        val record = pipeline.import("a.vpnconf.json", file(wireGuard("wg1"), wireGuard("wg2"), settings = """{"defaultConnectTarget":"profile:wg2"}"""))

        assertEquals(ImportStatus.SUCCESS, record.status)
        assertEquals(2, record.profilesImported)
        assertEquals(setOf("wg1", "wg2"), profiles.all.keys)
        assertTrue(profiles.all.values.all { it.source == ProfileSource.FILE_IMPORT && it.locked })
        val keyRef = (profiles.all.getValue("wg1").settings as ProtocolSettings.WireGuard).privateKeyRef
        assertEquals(key(1), secrets.values[keyRef])
        assertEquals("wg2", defaultProfile)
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
    fun `profiles without an engine import with a warning, and a broken file fails`() = runTest {
        val ovpn = """{"id":"o","name":"o","protocol":"openvpn","openvpn":{"config":"client"}}"""
        val record = pipeline.import("a.vpnconf.json", file(ovpn))
        assertEquals(ImportStatus.SUCCESS, record.status)
        assertEquals(listOf("OpenVPN profiles were saved but cannot connect yet: this version has no OpenVPN engine"), record.warnings)

        val broken = pipeline.import("b.vpnconf.json", "{".toByteArray())
        assertEquals(ImportStatus.FAILED, broken.status)
        assertTrue(broken.errors.single().startsWith("Not valid JSON"))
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
        override suspend fun hasImported(sha256: String) =
            records.any { it.sha256 == sha256 && it.status in setOf(ImportStatus.SUCCESS, ImportStatus.PARTIAL) }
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
        override fun connectDefault() = Unit
        override fun disconnect() { disconnects++ }
    }

    private object StubEngine : TunnelEngine {
        override val protocol = Protocol.WIREGUARD
        override val state = MutableStateFlow<EngineState>(EngineState.Idle)
        override suspend fun start(profile: Profile, tun: TunFdProvider) = Result.success(Unit)
        override suspend fun stop() = Unit
        override suspend fun statistics(): EngineStats? = null
    }
}
