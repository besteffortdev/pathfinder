package com.pathfinder.vpn.tunnel.orchestrator

import android.os.ParcelFileDescriptor
import com.pathfinder.vpn.core.database.FailoverGroupRepository
import com.pathfinder.vpn.core.database.ProfileRepository
import com.pathfinder.vpn.core.model.ConnectTarget
import com.pathfinder.vpn.core.model.FailoverGroup
import com.pathfinder.vpn.core.model.FailoverPolicy
import com.pathfinder.vpn.core.model.HealthCheck
import com.pathfinder.vpn.core.model.NetworkOptions
import com.pathfinder.vpn.core.model.Profile
import com.pathfinder.vpn.core.model.ProfileSource
import com.pathfinder.vpn.core.model.Protocol
import com.pathfinder.vpn.core.model.ProtocolSettings
import com.pathfinder.vpn.core.model.SecretRef
import com.pathfinder.vpn.core.model.SplitTunnel
import com.pathfinder.vpn.core.model.Transport
import com.pathfinder.vpn.core.model.TunnelState
import com.pathfinder.vpn.tunnel.api.EngineRegistry
import com.pathfinder.vpn.tunnel.api.EngineState
import com.pathfinder.vpn.tunnel.api.EngineStats
import com.pathfinder.vpn.tunnel.api.RouteCalculator
import com.pathfinder.vpn.tunnel.api.SignInPrompts
import com.pathfinder.vpn.tunnel.api.TunConfig
import com.pathfinder.vpn.tunnel.api.TunFdProvider
import com.pathfinder.vpn.tunnel.api.TunnelEngine
import java.time.Instant
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class DefaultConnectionManagerTest {
    private fun profile(id: String, protocol: Protocol = Protocol.WIREGUARD) = Profile(
        id = id,
        name = id.uppercase(),
        protocol = protocol,
        source = ProfileSource.USER,
        locked = false,
        network = NetworkOptions(),
        settings = ProtocolSettings.WireGuard(SecretRef("k"), listOf("10.0.0.2/32"), peers = emptyList()),
        updatedAt = Instant.EPOCH,
    )

    private var all = listOf(profile("p1"), profile("p2"), profile("o1", Protocol.OPENVPN), profile("i1", Protocol.IKEV2))

    private class RecordingHost : TunnelHost {
        var starts = 0
        var stops = 0
        override fun start() { starts++ }
        override fun stop() { stops++ }
    }

    /** Fails for the profile ids in [failing]. */
    private class StubEngine(
        var failing: Set<String> = emptySet(),
        override val protocol: Protocol = Protocol.WIREGUARD,
        val started: MutableList<String> = mutableListOf(),
    ) : TunnelEngine {
        var stops = 0
        override var transportLoss: CompletableDeferred<String>? = null
        var stallStart = false
        var onStart: () -> Unit = {}
        override val state = MutableStateFlow<EngineState>(EngineState.Idle)
        override suspend fun start(profile: Profile, tun: TunFdProvider): Result<Unit> {
            started += profile.id
            onStart()
            transportLoss = if (profile.usesRelay) CompletableDeferred() else null
            if (stallStart) awaitCancellation()
            return if (profile.id in failing) Result.failure(IllegalStateException("handshake timed out")) else Result.success(Unit)
        }
        override suspend fun stop() { stops++ }
        override suspend fun statistics(): EngineStats? = null
    }

    private val profiles = object : ProfileRepository {
        override fun observeAll(): Flow<List<Profile>> = flowOf(all)
        override suspend fun get(id: String) = all.firstOrNull { it.id == id }
        override suspend fun upsert(profile: Profile) = Unit
        override suspend fun delete(id: String) = Unit
        override suspend fun applyImport(upsert: List<Profile>, delete: List<String>) = Unit
    }

    private val group = FailoverGroup("g", "Auto", listOf("gone", "o1", "p1", "p2"), FailoverPolicy(loop = false), ProfileSource.USER, false)
    private val mixed = FailoverGroup("mix", "Mixed", listOf("i1", "o1", "p1"), FailoverPolicy(loop = false), ProfileSource.USER, false)

    private val groups = object : FailoverGroupRepository {
        override fun observeAll(): Flow<List<FailoverGroup>> = flowOf(listOf(group, mixed))
        override suspend fun get(id: String) = (listOf(group, mixed) + relayGroups).firstOrNull { it.id == id }
        override suspend fun upsert(group: FailoverGroup) = Unit
        override suspend fun delete(id: String) = Unit
        override suspend fun applyImport(upsert: List<FailoverGroup>, delete: List<String>) = Unit
    }

    private val relayGroups = listOf("relay" to "direct", "direct" to "relay").map { (first, second) ->
        FailoverGroup("$first-first", first, listOf(first, second), FailoverPolicy(loop = true, retriesPerProfile = 1, failBack = false), ProfileSource.USER, false)
    }

    private fun relayAndDirect() {
        policy = TunnelPolicy()
        all = listOf(
            profile("relay").copy(network = NetworkOptions(transport = Transport.WebSocket("wss://relay.example.com"))),
            profile("direct"),
        )
    }

    private class RecordingTun : HostTun {
        val events = mutableListOf<String>()
        override var hasTun = false
        override fun establish(config: TunConfig): ParcelFileDescriptor = error("not used")
        override fun protect(socketFd: Int) = true
        override fun block(config: TunConfig) { events += "block"; hasTun = true }
        override fun release() { events += "release"; hasTun = false }
        var canHold = false
        var awaitedRoutes = 0
        var routesReady = true
        var dataPath = CompletableDeferred(true)
        override suspend fun awaitDataPath() = dataPath.await()
        override suspend fun awaitRoutes() = routesReady.also { awaitedRoutes++ }
        override fun hold() = canHold.also { if (it) events += "hold" }
    }

    private var verifications = 0
    private val healthy = object : HealthMonitor {
        override suspend fun verify(engine: TunnelEngine, check: HealthCheck) { verifications++ }
        override suspend fun watch(engine: TunnelEngine, check: HealthCheck, every: kotlin.time.Duration, failuresAllowed: Int, failed: (String) -> Unit): String =
            awaitCancellation()
    }

    private val network = object : NetworkMonitor {
        override val available = MutableStateFlow(true)
    }

    private val host = RecordingHost()
    private val tun = RecordingTun()
    private val targetChanges = MutableStateFlow(0)
    private var defaultTarget: ConnectTarget? = null
        set(value) { field = value; targetChanges.value++ }
    private val defaults = object : DefaultTargetSource {
        override suspend fun defaultTarget() = this@DefaultConnectionManagerTest.defaultTarget
        override val changes = targetChanges.map {}
    }
    private val systemVpn = SystemVpnStatus()
    private var policy = TunnelPolicy(allowedProtocols = setOf(Protocol.WIREGUARD))

    private fun manager(engine: TunnelEngine) = DefaultConnectionManager(
        EngineRegistry(mapOf(engine.protocol to engine)), profiles, groups, host, defaults, { policy }, healthy, network, { _, _, _, _ -> }, SignInPrompts(), systemVpn,
    )

    private fun relayEngine(): StubEngine {
        policy = TunnelPolicy()
        all = listOf(profile("ike", Protocol.IKEV2).copy(
            network = NetworkOptions(transport = Transport.WebSocket("wss://relay.example.com")),
            settings = ProtocolSettings.Ikev2("vpn.example.com", auth = ProtocolSettings.Ikev2.Auth.Psk(SecretRef("k"))),
        ))
        return StubEngine(protocol = Protocol.IKEV2)
    }

    @Test
    fun `WireGuard waits for traffic after a new handshake on the replacement relay`() = runTest {
        verifyRelayRestart(Protocol.WIREGUARD, profile("wg").settings)
    }

    @Test
    fun `OpenVPN waits for traffic after a new connection on the replacement relay`() = runTest {
        verifyRelayRestart(Protocol.OPENVPN, ProtocolSettings.OpenVpn("remote vpn.example.com 443 tcp"))
    }

    private fun TestScope.verifyRelayRestart(protocol: Protocol, settings: ProtocolSettings) {
        policy = TunnelPolicy()
        val networkOptions = NetworkOptions(transport = Transport.WebSocket("wss://relay.example.com"))
        all = listOf(profile("vpn", protocol).copy(network = networkOptions, settings = settings))
        val engine = StubEngine(protocol = protocol)
        val manager = manager(engine)
        val config = TunConfig("vpn", listOf("10.1.0.2/32"))
        assertEquals(true, config.merge(networkOptions).verifyDataPath)
        assertEquals(false, blockingConfig(networkOptions, policy).verifyDataPath)
        assertEquals(false, config.merge(NetworkOptions()).verifyDataPath)
        manager.connect(ConnectTarget.Single("vpn"))
        tun.dataPath = CompletableDeferred()
        startInBackground(manager)
        assertInstanceOf(TunnelState.Connecting::class.java, manager.state.value)
        tun.dataPath.complete(true)
        runCurrent()
        assertInstanceOf(TunnelState.Connected::class.java, manager.state.value)
        tun.events.clear()

        tun.dataPath = CompletableDeferred(false)
        engine.transportLoss!!.complete("WebSocket closed")
        runCurrent()
        assertEquals(true, (manager.state.value as TunnelState.Connecting).reconnecting)
        assertEquals(true, "block" in tun.events)
        assertEquals(2, engine.stops)
        tun.dataPath = CompletableDeferred(true)
        advanceTimeBy(6.seconds)
        runCurrent()
        assertEquals(3, verifications)
        assertEquals(listOf("vpn", "vpn", "vpn"), engine.started)
        assertEquals(false, "release" in tun.events)
        assertInstanceOf(TunnelState.Connected::class.java, manager.state.value)
    }

    @Test
    fun `a timed out relayed OpenVPN restart stops the attempt before backoff and keeps routes held`() = runTest {
        policy = TunnelPolicy(connectTimeoutSec = 2)
        val engine = StubEngine(protocol = Protocol.OPENVPN)
        all = listOf(profile("vpn", Protocol.OPENVPN).copy(
            network = NetworkOptions(transport = Transport.WebSocket("wss://relay.example.com")),
            settings = ProtocolSettings.OpenVpn("remote vpn.example.com 1194 udp"),
        ))
        val manager = manager(engine)
        manager.connect(ConnectTarget.Single("vpn"))
        startInBackground(manager)
        tun.events.clear()
        engine.stallStart = true
        engine.transportLoss!!.complete("WebSocket EOF")
        advanceTimeBy(3.seconds)
        runCurrent()
        assertEquals(2, engine.stops)
        assertEquals(true, tun.hasTun)
        assertEquals(false, "release" in tun.events)
        assertEquals(true, (manager.state.value as TunnelState.Connecting).reconnecting)
    }

    @Test
    fun `relay loss holds the tun offline and waits for decrypted traffic after renegotiation`() = runTest {
        val engine = relayEngine()
        val manager = manager(engine)
        manager.connect(ConnectTarget.Single("ike"))
        startInBackground(manager)
        assertInstanceOf(TunnelState.Connected::class.java, manager.state.value)
        tun.events.clear()
        tun.canHold = true
        tun.dataPath = CompletableDeferred()
        network.available.value = false
        engine.transportLoss!!.complete("WebSocket EOF")
        runCurrent()
        assertEquals(true, (manager.state.value as TunnelState.Connecting).reconnecting)
        assertEquals(listOf("hold"), tun.events)
        assertEquals(1, engine.stops)

        network.available.value = true
        runCurrent()
        assertEquals(listOf("ike", "ike"), engine.started)
        assertEquals(2, verifications)
        assertEquals(true, (manager.state.value as TunnelState.Connecting).reconnecting)
        assertEquals(false, "release" in tun.events)
        tun.dataPath.complete(true)
        runCurrent()
        assertInstanceOf(TunnelState.Connected::class.java, manager.state.value)
    }

    @Test
    fun `another loss while checking the replacement cannot restore Connected or release traffic`() = runTest {
        val engine = relayEngine()
        val manager = manager(engine)
        manager.connect(ConnectTarget.Single("ike"))
        startInBackground(manager)
        tun.events.clear()
        tun.dataPath = CompletableDeferred()
        engine.transportLoss!!.complete("WebSocket EOF")
        runCurrent()
        engine.transportLoss!!.complete("WebSocket EOF again")
        runCurrent()
        tun.dataPath.complete(true)
        runCurrent()
        assertInstanceOf(TunnelState.Connecting::class.java, manager.state.value)
        assertEquals(false, "release" in tun.events)
        assertEquals(true, "block" in tun.events)
        advanceTimeBy(6.seconds)
        runCurrent()
        assertEquals(3, engine.started.size)
        assertInstanceOf(TunnelState.Connected::class.java, manager.state.value)
    }

    @Test
    fun `a WebSocket and a live SA alone cannot pass IPsec verification`() = runTest {
        val engine = relayEngine()
        val manager = manager(engine)
        tun.dataPath = CompletableDeferred(false)
        manager.connect(ConnectTarget.Single("ike"))
        startInBackground(manager)
        assertInstanceOf(TunnelState.Error::class.java, manager.state.value)
        assertEquals(1, verifications)
    }

    @Test
    fun `a relay that never connected leaves the group's direct backup available`() = runTest {
        relayAndDirect()
        val engine = StubEngine(failing = setOf("relay"))
        val manager = manager(engine)
        manager.connect(ConnectTarget.Group("relay-first"))
        startInBackground(manager)
        assertEquals(listOf("relay", "direct"), engine.started)
        assertEquals("direct", assertInstanceOf(TunnelState.Connected::class.java, manager.state.value).profileId)
    }

    @Test
    fun `later rounds still try the direct profile, and nothing is blocked without the kill switch`() = runTest {
        relayAndDirect()
        val engine = StubEngine(failing = setOf("relay", "direct"))
        engine.onStart = { tun.hasTun = true } // WireGuard has its tun before the handshake
        val manager = manager(engine)
        manager.connect(ConnectTarget.Group("direct-first"))
        startInBackground(manager)
        assertEquals(listOf("direct", "relay"), engine.started)
        engine.failing = setOf("relay")
        advanceTimeBy(6.seconds)
        runCurrent()
        assertEquals(listOf("direct", "relay", "direct"), engine.started)
        assertEquals("direct", assertInstanceOf(TunnelState.Connected::class.java, manager.state.value).profileId)
        assertEquals(setOf("release"), tun.events.toSet())
    }

    @Test
    fun `after a connected relay is lost the direct profile stays out`() = runTest {
        relayAndDirect()
        val engine = StubEngine()
        val manager = manager(engine)
        manager.connect(ConnectTarget.Group("relay-first"))
        startInBackground(manager)
        engine.failing = setOf("relay")
        tun.events.clear()
        engine.transportLoss!!.complete("WebSocket EOF")
        advanceTimeBy(5.minutes)
        assertEquals(setOf("relay"), engine.started.toSet())
        assertEquals(false, "release" in tun.events)
    }

    @Test
    fun `always reconnect takes a default chosen after the relay was lost, not the one from before`() = runTest {
        relayAndDirect()
        all = all + profile("new")
        policy = TunnelPolicy(alwaysReconnect = true)
        defaultTarget = ConnectTarget.Single("direct")
        val engine = StubEngine()
        val manager = manager(engine)
        manager.connect(ConnectTarget.Single("relay"))
        startInBackground(manager)
        engine.failing = setOf("relay")
        tun.events.clear()
        engine.transportLoss!!.complete("WebSocket EOF")
        advanceTimeBy(RETRY_DELAY * 3 + 1.seconds)
        assertEquals(setOf("relay"), engine.started.toSet())

        defaultTarget = ConnectTarget.Single("new")
        advanceTimeBy(RETRY_DELAY + 1.seconds)
        assertEquals("new", assertInstanceOf(TunnelState.Connected::class.java, manager.state.value).profileId)
        assertEquals(false, "release" in tun.events) // blocked until the new target was up
    }

    @Test
    fun `always reconnect follows a profile whose relay was removed`() = runTest {
        relayAndDirect()
        policy = TunnelPolicy(alwaysReconnect = true)
        val engine = StubEngine()
        val manager = manager(engine)
        manager.connect(ConnectTarget.Single("relay"))
        startInBackground(manager)
        engine.failing = setOf("relay")
        engine.transportLoss!!.complete("WebSocket EOF")
        runCurrent()
        all = listOf(profile("relay"))
        engine.failing = emptySet()
        advanceTimeBy(RETRY_DELAY + 1.seconds)
        assertEquals("relay", assertInstanceOf(TunnelState.Connected::class.java, manager.state.value).profileId)
    }

    @Test
    fun `always-on with nothing to connect to yet waits for the managed profiles`() = runTest {
        systemVpn.state.value = SystemVpn(alwaysOn = true, lockdown = true)
        val manager = manager(StubEngine())

        startInBackground(manager)
        advanceTimeBy(10.minutes)
        assertEquals(TunnelState.Disconnected, manager.state.value)
        assertEquals(0, host.stops)

        defaultTarget = ConnectTarget.Single("p1")
        runCurrent()
        assertEquals("p1", assertInstanceOf(TunnelState.Connected::class.java, manager.state.value).profileId)
    }

    @Test
    fun `a delayed first profile uses the retry policy delivered with it`() = runTest {
        val engine = StubEngine(failing = setOf("p1"))
        val manager = manager(engine)
        startInBackground(manager)

        policy = TunnelPolicy(alwaysReconnect = true)
        defaultTarget = ConnectTarget.Single("p1")
        runCurrent()
        assertEquals(0, host.stops)
        defaultTarget = ConnectTarget.Single("p2")
        advanceTimeBy(RETRY_DELAY + 1.seconds)

        assertEquals(listOf("p1", "p2"), engine.started)
        assertEquals("p2", assertInstanceOf(TunnelState.Connected::class.java, manager.state.value).profileId)
    }

    @Test
    fun `without always-on a start with no target gives up after a short wait`() = runTest {
        val manager = manager(StubEngine())

        startInBackground(manager)
        advanceTimeBy(16.seconds)

        assertEquals(TunnelState.Error(null, "No connect target"), manager.state.value)
        assertEquals(1, host.stops)
    }

    @Test
    fun `always-on keeps retrying a profile that never connected`() = runTest {
        systemVpn.state.value = SystemVpn(alwaysOn = true, lockdown = false)
        val engine = StubEngine(failing = setOf("p1"))
        val manager = manager(engine)

        manager.connect(ConnectTarget.Single("p1"))
        startInBackground(manager)
        advanceTimeBy(30.minutes)

        assertEquals(true, engine.started.size > 3)
        assertEquals(0, host.stops)
    }

    @Test
    fun `a route timeout stops the attempt before verification and follows the blocking policy`() = runTest {
        policy = TunnelPolicy(killSwitch = true, blockOnStop = true)
        val engine = StubEngine()
        val manager = manager(engine)
        tun.routesReady = false
        manager.connect(ConnectTarget.Single("p1"))
        startInBackground(manager)

        assertEquals(0, verifications)
        assertEquals(1, engine.stops)
        assertEquals(TunnelState.Blocking("P1: Android did not confirm the VPN routes"), manager.state.value)
        assertEquals(0, host.stops)
    }

    @Test
    fun `a connect waits for the new routes before its health check`() = runTest {
        val manager = manager(StubEngine())

        manager.connect(ConnectTarget.Single("p1"))
        startInBackground(manager)

        assertEquals(1, tun.awaitedRoutes)
        assertEquals(true, manager.state.value is TunnelState.Connected)
    }

    /** A session that connects never returns from start(). */
    private fun TestScope.startInBackground(manager: DefaultConnectionManager) {
        backgroundScope.launch { manager.start(tun) }
        runCurrent()
    }

    @Test
    fun `connect starts the host and the engine brings the profile up`() = runTest {
        val manager = manager(StubEngine())

        manager.connect(ConnectTarget.Single("p1"))
        assertEquals(1, host.starts)
        startInBackground(manager)

        val state = assertInstanceOf(TunnelState.Connected::class.java, manager.state.value)
        assertEquals("p1", state.profileId)
        assertEquals(0, host.stops)
        assertEquals(listOf("release"), tun.events)
    }

    @Test
    fun `a single profile that fails to connect is an error, releases the engine and stops the host`() = runTest {
        val engine = StubEngine(failing = setOf("p1"))
        val manager = manager(engine)

        manager.connect(ConnectTarget.Single("p1"))
        manager.start(tun)

        assertEquals(TunnelState.Error("p1", "P1: handshake timed out"), manager.state.value)
        assertEquals(true, engine.stops > 0)
        assertEquals(1, host.stops)
    }

    @Test
    fun `targets that cannot connect are errors`() = runTest {
        val manager = manager(StubEngine())

        manager.connect(ConnectTarget.Single("missing"))
        manager.start(tun)
        assertEquals(TunnelState.Error("missing", "Profile not found"), manager.state.value)

        manager.connect(ConnectTarget.Single("o1"))
        manager.start(tun)
        assertEquals(TunnelState.Error("o1", "OpenVPN is not allowed by your organization"), manager.state.value)

        manager.start(tun)
        assertEquals(TunnelState.Error(null, "No connect target"), manager.state.value)
    }

    @Test
    fun `always-on or tile start connects to the default target`() = runTest {
        defaultTarget = ConnectTarget.Single("p1")
        val manager = manager(StubEngine())
        manager.connectDefault()
        startInBackground(manager)
        assertInstanceOf(TunnelState.Connected::class.java, manager.state.value)
    }

    @Test
    fun `a group skips missing and disallowed profiles and fails over in order`() = runTest {
        val engine = StubEngine(failing = setOf("p1"))
        val manager = manager(engine)

        manager.connect(ConnectTarget.Group("g"))
        startInBackground(manager)

        assertEquals(listOf("p1", "p2"), engine.started)
        val state = assertInstanceOf(TunnelState.Connected::class.java, manager.state.value)
        assertEquals("p2", state.profileId)
        assertEquals("g", state.groupId)
    }

    @Test
    fun `a group fails over across protocols, each profile on its own protocol's engine`() = runTest {
        policy = TunnelPolicy(allowedProtocols = setOf(Protocol.IKEV2, Protocol.OPENVPN, Protocol.WIREGUARD))
        val order = mutableListOf<String>()
        val ikev2 = StubEngine(setOf("i1"), Protocol.IKEV2, order)
        val openVpn = StubEngine(setOf("o1"), Protocol.OPENVPN, order)
        val wireGuard = StubEngine(protocol = Protocol.WIREGUARD, started = order)
        val engines = mapOf(Protocol.IKEV2 to ikev2, Protocol.OPENVPN to openVpn, Protocol.WIREGUARD to wireGuard)
        val manager = DefaultConnectionManager(EngineRegistry(engines), profiles, groups, host, defaults, { policy }, healthy, network, { _, _, _, _ -> }, SignInPrompts(), systemVpn)

        manager.connect(ConnectTarget.Group("mix"))
        startInBackground(manager)

        assertEquals(listOf("i1", "o1", "p1"), order)
        val state = assertInstanceOf(TunnelState.Connected::class.java, manager.state.value)
        assertEquals("p1", state.profileId)
        // The engines that failed were released before the next protocol started.
        assertEquals(true, ikev2.stops > 0 && openVpn.stops > 0)
    }

    @Test
    fun `the kill switch blocks traffic between attempts and, with block on stop, after the end`() = runTest {
        policy = TunnelPolicy(killSwitch = true, blockOnStop = true)
        val manager = manager(StubEngine(failing = setOf("p1", "p2")))

        manager.connect(ConnectTarget.Group("g"))
        manager.start(tun)

        assertEquals(listOf("block", "block", "block"), tun.events)
        assertEquals(TunnelState.Blocking("P2: handshake timed out"), manager.state.value)
        assertEquals(0, host.stops)
    }

    @Test
    fun `switching away from a working tunnel blocks until the new target connects, kill switch or not`() = runTest {
        val manager = manager(StubEngine(failing = setOf("p1")))
        tun.hasTun = true // connected to something else

        manager.connect(ConnectTarget.Group("g"))
        startInBackground(manager)

        assertEquals(listOf("block", "block"), tun.events) // p1 failed, p2 connected: never released
        assertInstanceOf(TunnelState.Connected::class.java, manager.state.value)
    }

    @Test
    fun `a failed switch stays blocked, even without the kill switch`() = runTest {
        val manager = manager(StubEngine(failing = setOf("p1")))
        tun.hasTun = true

        manager.connect(ConnectTarget.Single("p1"))
        manager.start(tun)

        assertEquals(listOf("block", "block"), tun.events)
        assertEquals(TunnelState.Blocking("P1: handshake timed out"), manager.state.value)
        assertEquals(0, host.stops) // traffic stays blocked until the user disconnects
    }

    @Test
    fun `a switch holds the running tun in place instead of swapping it`() = runTest {
        val manager = manager(StubEngine(failing = setOf("p1")))
        tun.hasTun = true
        tun.canHold = true

        manager.connect(ConnectTarget.Single("p1"))
        manager.start(tun)

        assertEquals(listOf("hold", "hold"), tun.events)
        assertEquals(TunnelState.Blocking("P1: handshake timed out"), manager.state.value)
    }

    @Test
    fun `under lockdown attempts hold the tun even without the kill switch`() = runTest {
        // alwaysOn off only so that the plan ends: lockdown alone decides.
        systemVpn.state.value = SystemVpn(alwaysOn = false, lockdown = true)
        val manager = manager(StubEngine(failing = setOf("p1")))

        manager.connect(ConnectTarget.Single("p1"))
        manager.start(tun)

        assertEquals(listOf("block", "block"), tun.events)
        assertEquals(TunnelState.Blocking("P1: handshake timed out"), manager.state.value)
        assertEquals(0, host.stops)
    }

    @Test
    fun `a fresh connect that fails still ends released without the kill switch`() = runTest {
        val manager = manager(StubEngine(failing = setOf("p1")))

        manager.connect(ConnectTarget.Single("p1"))
        manager.start(tun)

        assertEquals(listOf("release"), tun.events)
        assertEquals(TunnelState.Error("p1", "P1: handshake timed out"), manager.state.value)
        assertEquals(1, host.stops)
    }

    @Test
    fun `the blocking tun points DNS at sinks inside it, whatever the split tunnel routes`() {
        val blocking = blockingConfig(NetworkOptions(dnsServers = listOf("9.9.9.9")), TunnelPolicy())
        assertEquals(true, blocking.sinkDns)
        val sunk = blocking.withSinkDns()
        assertEquals(listOf(TunConfig.SINK_DNS_V4, TunConfig.SINK_DNS_V6), sunk.dnsServers)
        assertEquals(listOf("0.0.0.0/0", "::/0", "192.0.2.53/32", "100::53/128"), sunk.routes)

        // Chosen IPv4 routes only: the sink gets a host route, and no IPv6 sink (it would route IPv6).
        val split = NetworkOptions(splitTunnel = SplitTunnel(includedRoutes = listOf("10.0.0.0/8")))
        val chosen = blockingConfig(split, TunnelPolicy()).withSinkDns()
        assertEquals(listOf(TunConfig.SINK_DNS_V4), chosen.dnsServers)
        assertEquals(listOf("10.0.0.0/8", "192.0.2.53/32"), chosen.routes)
    }

    @Test
    fun `profile options win over the engine, and the managed policy over the profile`() {
        val negotiated = TunConfig("s", listOf("10.0.0.2/32"), routes = listOf("0.0.0.0/0"), dnsServers = listOf("10.0.0.1"), mtu = 1280)
        assertEquals(negotiated, negotiated.merge(NetworkOptions()))

        val split = SplitTunnel(SplitTunnel.AppMode.EXCLUDE, listOf("com.bank"), excludedRoutes = listOf("192.0.2.0/24"))
        val merged = negotiated.merge(NetworkOptions(dnsServers = listOf("1.1.1.1"), mtu = 1400, splitTunnel = split))
        assertEquals(listOf("1.1.1.1"), merged.dnsServers)
        assertEquals(1400, merged.mtu)
        assertEquals(listOf("com.bank"), merged.disallowedApps)
        assertEquals(listOf("192.0.2.0/24"), merged.excludedRoutes)

        val managed = TunnelPolicy(splitAppMode = SplitTunnel.AppMode.INCLUDE_ONLY, splitPackages = listOf("com.mail"), allowLan = true)
        val enforced = negotiated.merge(NetworkOptions(splitTunnel = split), managed)
        assertEquals(listOf("com.mail"), enforced.allowedApps)
        assertEquals(emptyList<String>(), enforced.disallowedApps)
        // The LAN ranges, less the VPN's own DNS server.
        assertEquals(listOf("192.0.2.0/24") + RouteCalculator.without(RouteCalculator.LAN, listOf("10.0.0.1")), enforced.excludedRoutes)

        val chosen = negotiated.merge(NetworkOptions(splitTunnel = SplitTunnel(includedRoutes = listOf("10.0.0.0/8"))))
        assertEquals(listOf("10.0.0.0/8"), chosen.routes)
        assertEquals(true, chosen.allowUnroutedFamilies)
    }

    @Test
    fun `nudges go to a DNS server or an address inside the first IPv4 route`() {
        assertEquals("10.0.0.1", TunConfig("s", emptyList(), dnsServers = listOf("10.0.0.1")).nudgeTarget())
        assertEquals("10.8.0.1", TunConfig("s", emptyList(), routes = listOf("::/0", "10.8.0.0/16")).nudgeTarget())
        assertEquals("1.1.1.1", TunConfig("s", emptyList(), routes = listOf("0.0.0.0/0")).nudgeTarget())
        assertEquals("192.0.2.7", TunConfig("s", emptyList(), routes = listOf("192.0.2.7/32")).nudgeTarget())
    }

    @Test
    fun `always reconnect never gives up on a failing profile`() = runTest {
        policy = TunnelPolicy(alwaysReconnect = true)
        val engine = StubEngine(failing = setOf("p1"))
        val manager = manager(engine)

        manager.connect(ConnectTarget.Single("p1"))
        startInBackground(manager)
        advanceTimeBy(RETRY_DELAY * 3 + 1.seconds)
        runCurrent()

        assertEquals(listOf("p1", "p1", "p1", "p1"), engine.started)
        val state = assertInstanceOf(TunnelState.Connecting::class.java, manager.state.value)
        assertEquals("P1: handshake timed out (trying again in 10 s)", state.lastError)
        assertEquals(0, host.stops)
    }

    @Test
    fun `always reconnect plans again, so a profile delivered later connects`() = runTest {
        policy = TunnelPolicy(alwaysReconnect = true)
        val engine = StubEngine()
        val manager = manager(engine)

        manager.connect(ConnectTarget.Single("late"))
        startInBackground(manager)
        assertEquals("Profile not found (trying again in 10 s)", assertInstanceOf(TunnelState.Connecting::class.java, manager.state.value).lastError)

        all = all + profile("late")
        advanceTimeBy(RETRY_DELAY + 1.seconds)
        runCurrent()

        assertEquals(listOf("late"), engine.started)
        assertEquals("late", assertInstanceOf(TunnelState.Connected::class.java, manager.state.value).profileId)
    }

    @Test
    fun `a restart for new filter settings keeps the running target when the default is another one`() = runTest {
        defaultTarget = ConnectTarget.Single("p1")
        val manager = manager(StubEngine())
        manager.connect(ConnectTarget.Single("p2"))
        val session = backgroundScope.launch { manager.start(tun) }
        runCurrent()
        assertEquals("p2", (manager.state.value as TunnelState.Connected).profileId)

        manager.keepTarget()
        session.cancel()
        startInBackground(manager)
        assertEquals("p2", (manager.state.value as TunnelState.Connected).profileId)
    }
}
