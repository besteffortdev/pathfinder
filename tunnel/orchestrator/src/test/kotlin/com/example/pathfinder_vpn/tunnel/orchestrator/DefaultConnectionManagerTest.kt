package com.example.pathfinder_vpn.tunnel.orchestrator

import android.os.ParcelFileDescriptor
import com.example.pathfinder_vpn.core.database.ProfileRepository
import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.NetworkOptions
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.ProfileSource
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.SecretRef
import com.example.pathfinder_vpn.core.model.TunnelState
import com.example.pathfinder_vpn.tunnel.api.EngineRegistry
import com.example.pathfinder_vpn.tunnel.api.EngineState
import com.example.pathfinder_vpn.tunnel.api.EngineStats
import com.example.pathfinder_vpn.tunnel.api.TunConfig
import com.example.pathfinder_vpn.tunnel.api.TunFdProvider
import com.example.pathfinder_vpn.tunnel.api.TunnelEngine
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class DefaultConnectionManagerTest {
    private val profile = Profile(
        id = "p1",
        name = "Test",
        protocol = Protocol.WIREGUARD,
        source = ProfileSource.USER,
        locked = false,
        network = NetworkOptions(),
        settings = ProtocolSettings.WireGuard(SecretRef("k"), listOf("10.0.0.2/32"), peers = emptyList()),
        updatedAt = Instant.EPOCH,
    )

    private class RecordingHost : TunnelHost {
        var starts = 0
        var stops = 0
        override fun start() { starts++ }
        override fun stop() { stops++ }
    }

    private class StubEngine(private val result: Result<Unit>) : TunnelEngine {
        var stopped = false
        override val protocol = Protocol.WIREGUARD
        override val state = MutableStateFlow<EngineState>(EngineState.Idle)
        override suspend fun start(profile: Profile, tun: TunFdProvider) = result
        override suspend fun stop() { stopped = true }
        override suspend fun statistics(): EngineStats? = null
    }

    private val profiles = object : ProfileRepository {
        override fun observeAll(): Flow<List<Profile>> = flowOf(listOf(profile))
        override suspend fun get(id: String) = profile.takeIf { it.id == id }
        override suspend fun upsert(profile: Profile) = Unit
        override suspend fun delete(id: String) = Unit
        override suspend fun applyImport(upsert: List<Profile>, delete: List<String>) = Unit
    }

    private val tun = object : TunFdProvider {
        override fun establish(config: TunConfig): ParcelFileDescriptor = error("not used")
        override fun protect(socketFd: Int) = true
    }

    private val host = RecordingHost()
    private var defaultTarget: ConnectTarget? = null

    private fun manager(engine: TunnelEngine) =
        DefaultConnectionManager(EngineRegistry(mapOf(Protocol.WIREGUARD to engine)), profiles, host) { defaultTarget }

    @Test
    fun `connect starts the host and the engine brings the profile up`() = runTest {
        val manager = manager(StubEngine(Result.success(Unit)))

        manager.connect(ConnectTarget.Single("p1"))
        assertEquals(1, host.starts)
        manager.start(tun)

        val state = assertInstanceOf(TunnelState.Connected::class.java, manager.state.value)
        assertEquals("p1", state.profileId)
        assertEquals(0, host.stops)
    }

    @Test
    fun `engine failure becomes an error, releases the engine and stops the host`() = runTest {
        val engine = StubEngine(Result.failure(IllegalStateException("handshake timed out")))
        val manager = manager(engine)

        manager.connect(ConnectTarget.Single("p1"))
        manager.start(tun)

        assertEquals(TunnelState.Error("p1", "handshake timed out"), manager.state.value)
        assertEquals(true, engine.stopped)
        assertEquals(1, host.stops)
    }

    @Test
    fun `unknown profile is an error`() = runTest {
        val manager = manager(StubEngine(Result.success(Unit)))

        manager.connect(ConnectTarget.Single("missing"))
        manager.start(tun)

        assertEquals(TunnelState.Error("missing", "Profile not found"), manager.state.value)
    }

    @Test
    fun `always-on or tile start connects to the default profile`() = runTest {
        defaultTarget = ConnectTarget.Single("p1")
        val manager = manager(StubEngine(Result.success(Unit)))
        manager.connectDefault()
        manager.start(tun)
        assertInstanceOf(TunnelState.Connected::class.java, manager.state.value)
    }

    @Test
    fun `profile network options win over what the engine negotiated`() {
        val negotiated = TunConfig("s", listOf("10.0.0.2/32"), dnsServers = listOf("10.0.0.1"), mtu = 1280)
        assertEquals(negotiated, negotiated.merge(NetworkOptions()))
        val merged = negotiated.merge(NetworkOptions(dnsServers = listOf("1.1.1.1"), mtu = 1400))
        assertEquals(listOf("1.1.1.1"), merged.dnsServers)
        assertEquals(1400, merged.mtu)
    }

    @Test
    fun `service start without a target is an error`() = runTest {
        val manager = manager(StubEngine(Result.success(Unit)))

        manager.start(tun)

        assertEquals(TunnelState.Error(null, "No connect target"), manager.state.value)
    }
}
