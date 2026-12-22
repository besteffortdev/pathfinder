package com.pathfinder.vpn.tunnel.transport

import android.os.ParcelFileDescriptor
import com.pathfinder.vpn.core.model.NetworkOptions
import com.pathfinder.vpn.core.model.Profile
import com.pathfinder.vpn.core.model.ProfileSource
import com.pathfinder.vpn.core.model.Protocol
import com.pathfinder.vpn.core.model.ProtocolSettings
import com.pathfinder.vpn.core.model.SecretRef
import com.pathfinder.vpn.core.model.Transport
import com.pathfinder.vpn.core.model.TransportEndpoints
import com.pathfinder.vpn.core.secrets.SecretStore
import com.pathfinder.vpn.tunnel.api.EngineState
import com.pathfinder.vpn.tunnel.api.EngineStats
import com.pathfinder.vpn.tunnel.api.Relay
import com.pathfinder.vpn.tunnel.api.RelayFactory
import com.pathfinder.vpn.tunnel.api.RelayStats
import com.pathfinder.vpn.tunnel.api.RelayStatusSource
import com.pathfinder.vpn.tunnel.api.TunConfig
import com.pathfinder.vpn.tunnel.api.TunFdProvider
import com.pathfinder.vpn.tunnel.api.TunnelEngine
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TransportingEngineTest {
    private class FakeEngine(var result: Result<Unit> = Result.success(Unit)) : TunnelEngine {
        var started: Profile? = null
        var stopped = 0
        override val protocol = Protocol.WIREGUARD
        override val state: StateFlow<EngineState> = MutableStateFlow(EngineState.Idle)
        override suspend fun start(profile: Profile, tun: TunFdProvider): Result<Unit> {
            started = profile
            return result
        }
        override suspend fun stop() { stopped++ }
        override suspend fun statistics(): EngineStats? = null
    }

    private data class Opened(val target: String, val mode: TransportEndpoints.Mode, val credentials: String?)

    private class FakeRelays(private val fail: Exception? = null) : RelayFactory {
        val opened = mutableListOf<Opened>()
        var closed = 0
        var error = ""
        var onLoss: (() -> Unit)? = null
        var canMonitor = true
        override suspend fun webSocket(
            transport: Transport.WebSocket,
            target: String,
            mode: TransportEndpoints.Mode,
            credentials: String?,
            protect: (Int) -> Boolean,
            resolve: (String) -> List<java.net.InetAddress>,
        ): Relay {
            fail?.let { throw it }
            opened += Opened(target, mode, credentials)
            return object : Relay {
                override val localPort = 40000 + opened.size
                override val mode = mode
                override val server = "wss://relay.example.com"
                override val target = target
                override fun requireStableSession(onLoss: () -> Unit): Boolean {
                    this@FakeRelays.onLoss = onLoss
                    return canMonitor
                }
                override fun stats() = RelayStats(0, 0, 1, 0)
                override fun lastError() = error
                override fun close() { closed++ }
            }
        }
    }

    private class FakeSecrets(vararg values: Pair<SecretRef, String>) : SecretStore {
        val values = mutableMapOf(*values)
        override suspend fun put(ref: SecretRef, value: String) { values[ref] = value }
        override suspend fun get(ref: SecretRef) = values[ref]
        override suspend fun delete(ref: SecretRef) { values.remove(ref) }
    }

    private val tun = object : TunFdProvider {
        override fun establish(config: TunConfig): ParcelFileDescriptor = error("unused")
        override fun protect(socketFd: Int) = true
    }

    private fun profile(transport: Transport?) = Profile(
        id = "p", name = "Office", protocol = Protocol.WIREGUARD, source = ProfileSource.USER, locked = false,
        network = NetworkOptions(transport = transport),
        settings = ProtocolSettings.WireGuard(
            privateKeyRef = SecretRef("k"),
            addresses = listOf("10.0.0.2/32"),
            peers = listOf(ProtocolSettings.WireGuard.Peer("pub", endpoint = "vpn.example.com:51820", allowedIps = listOf("0.0.0.0/0"))),
        ),
        updatedAt = Instant.EPOCH,
    )

    private val ws = Transport.WebSocket(url = "wss://relay.example.com/secret")
    private val status = RelayStatusSource()

    private fun wrap(engine: TunnelEngine, relays: RelayFactory, secrets: SecretStore = FakeSecrets()) =
        TransportingEngine(engine, relays, secrets, status)

    @Test
    fun `without a transport the engine gets the profile as is`() = runTest {
        val engine = FakeEngine()
        val relays = FakeRelays()
        val p = profile(null)
        assertTrue(wrap(engine, relays).start(p, tun).isSuccess)
        assertSame(p, engine.started)
        assertTrue(relays.opened.isEmpty())
        assertNull(status.active.value)
    }

    @Test
    fun `the engine is pointed at the relay, which stops after it`() = runTest {
        val engine = FakeEngine()
        val relays = FakeRelays()
        val wrapped = wrap(engine, relays)
        assertTrue(wrapped.start(profile(ws), tun).isSuccess)
        assertEquals(listOf(Opened("vpn.example.com:51820", TransportEndpoints.Mode.UDP, null)), relays.opened)
        val started = engine.started!!
        assertEquals("127.0.0.1:40001", (started.settings as ProtocolSettings.WireGuard).peers.single().endpoint)
        assertEquals(ws, started.network.transport)
        val lost = requireNotNull(relays.onLoss)
        lost()
        assertTrue(wrapped.transportLoss!!.isCompleted)
        assertEquals(40001, status.active.value?.localPort)
        wrapped.stop()
        assertEquals(1, engine.stopped)
        assertEquals(1, relays.closed)
        assertNull(status.active.value)
    }

    @Test
    fun `OpenVPN over TCP and UDP retires a dropped relay and starts on a new local port`() = runTest {
        for (proto in listOf("tcp-client", "udp")) {
            val engine = FakeEngine()
            val relays = FakeRelays()
            val wrapped = wrap(engine, relays)
            val profile = profile(ws).copy(
                protocol = Protocol.OPENVPN,
                settings = ProtocolSettings.OpenVpn("proto $proto\nremote primary.example 1194\nremote backup.example 443"),
            )
            assertTrue(wrapped.start(profile, tun).isSuccess)
            assertEquals(if (proto == "udp") TransportEndpoints.Mode.UDP else TransportEndpoints.Mode.TCP, relays.opened.single().mode)
            val old = requireNotNull(relays.onLoss)
            old()
            assertTrue(wrapped.transportLoss!!.isCompleted)
            wrapped.stop()
            assertTrue(wrapped.start(profile, tun).isSuccess)
            val config = (engine.started!!.settings as ProtocolSettings.OpenVpn).ovpnConfig
            assertTrue("remote 127.0.0.1 40002" in config)
            assertFalse(".example" in config)
            old()
            assertFalse(wrapped.transportLoss!!.isCompleted)
            wrapped.stop()
        }
    }

    @Test
    fun `forcing TCP for a UDP-only engine fails before dialing and never falls back`() = runTest {
        val engine = FakeEngine()
        val relays = FakeRelays()
        val wrapped = wrap(engine, relays)
        val forced = profile(ws.copy(mode = Transport.WebSocket.Mode.TCP))
        val result = wrapped.start(forced, tun)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("needs UDP"))
        assertNull(engine.started)
        assertTrue(relays.opened.isEmpty())
    }

    @Test
    fun `an unmonitored relay never starts the VPN engine`() = runTest {
        val engine = FakeEngine()
        val relays = FakeRelays().apply { canMonitor = false }
        assertTrue(wrap(engine, relays).start(profile(ws), tun).isFailure)
        assertEquals(1, relays.closed)
        assertNull(status.active.value)
        assertNull(engine.started)
    }

    @Test
    fun `IPsec pins each session to a new relay and ignores a stale loss callback`() = runTest {
        val engine = FakeEngine()
        val relays = FakeRelays()
        val wrapped = wrap(engine, relays)
        val ike = profile(ws).copy(
            protocol = Protocol.IKEV2,
            settings = ProtocolSettings.Ikev2("vpn.example.com", auth = ProtocolSettings.Ikev2.Auth.Psk(SecretRef("k"))),
        )
        assertTrue(wrapped.start(ike, tun).isSuccess)
        val first = requireNotNull(relays.onLoss)
        first()
        assertTrue(wrapped.transportLoss!!.isCompleted)
        wrapped.stop()
        assertTrue(wrapped.start(ike, tun).isSuccess)
        first()
        assertFalse(wrapped.transportLoss!!.isCompleted)
        val next = engine.started!!.settings as ProtocolSettings.Ikev2
        assertEquals("127.0.0.1", next.server)
        assertEquals(40002, next.port)
        assertFalse(next.mobike)
        assertEquals("vpn.example.com:4500", relays.opened.last().target)
        wrapped.stop()
    }

    @Test
    fun `credentials come from the secret store`() = runTest {
        val relays = FakeRelays()
        val ref = SecretRef("c")
        wrap(FakeEngine(), relays, FakeSecrets(ref to "u:p")).start(profile(ws.copy(credentialsRef = ref)), tun)
        assertEquals("u:p", relays.opened.single().credentials)

        val missing = wrap(FakeEngine(), FakeRelays()).start(profile(ws.copy(credentialsRef = ref)), tun)
        assertEquals("The WebSocket relay's password is missing", missing.exceptionOrNull()?.message)
    }

    @Test
    fun `the relay start is recorded in the connection history`() = runTest {
        val events = mutableListOf<String>()
        val wrapped = TransportingEngine(FakeEngine(), FakeRelays(), FakeSecrets(), status) { kind, profile, _, detail ->
            events += "$kind $profile $detail"
        }
        wrapped.start(profile(ws), tun)
        wrapped.stop()
        // A relay without reconnects or failures adds nothing when it closes.
        assertEquals(listOf("RELAY Office through wss://relay.example.com to vpn.example.com:51820 over UDP"), events)
    }

    @Test
    fun `an explicit target wins`() = runTest {
        val relays = FakeRelays()
        wrap(FakeEngine(), relays).start(profile(ws.copy(target = "127.0.0.1:51820")), tun)
        assertEquals("127.0.0.1:51820", relays.opened.single().target)
    }

    @Test
    fun `a relay that does not start fails the attempt without starting the engine`() = runTest {
        val engine = FakeEngine()
        val result = wrap(engine, FakeRelays(IllegalStateException("HTTP 403"))).start(profile(ws), tun)
        assertEquals("HTTP 403", result.exceptionOrNull()?.message)
        assertNull(engine.started)
    }

    @Test
    fun `an engine failure carries the relay's error`() = runTest {
        val relays = FakeRelays().apply { error = "WebSocket closed" }
        val engine = FakeEngine(Result.failure(IllegalStateException("No handshake")))
        val result = wrap(engine, relays).start(profile(ws), tun)
        assertEquals("No handshake (WebSocket closed)", result.exceptionOrNull()?.message)
    }

    @Test
    fun `a bad transport is refused`() = runTest {
        val engine = FakeEngine()
        val result = wrap(engine, FakeRelays()).start(profile(ws.copy(url = "https://x")), tun)
        assertFalse(result.isSuccess)
        assertNull(engine.started)
    }

    @Test
    fun `a new start closes the previous relay`() = runTest {
        val relays = FakeRelays()
        val wrapped = wrap(FakeEngine(), relays)
        wrapped.start(profile(ws), tun)
        wrapped.start(profile(ws), tun)
        assertEquals(1, relays.closed)
        assertEquals(40002, status.active.value?.localPort)
    }
}
