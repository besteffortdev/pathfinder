package com.example.pathfinder_vpn.tunnel.transport

import android.os.ParcelFileDescriptor
import com.example.pathfinder_vpn.core.model.NetworkOptions
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.ProfileSource
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.SecretRef
import com.example.pathfinder_vpn.core.model.Transport
import com.example.pathfinder_vpn.core.model.TransportEndpoints
import com.example.pathfinder_vpn.core.secrets.SecretStore
import com.example.pathfinder_vpn.tunnel.api.EngineState
import com.example.pathfinder_vpn.tunnel.api.EngineStats
import com.example.pathfinder_vpn.tunnel.api.Relay
import com.example.pathfinder_vpn.tunnel.api.RelayFactory
import com.example.pathfinder_vpn.tunnel.api.RelayStats
import com.example.pathfinder_vpn.tunnel.api.RelayStatusSource
import com.example.pathfinder_vpn.tunnel.api.TunConfig
import com.example.pathfinder_vpn.tunnel.api.TunFdProvider
import com.example.pathfinder_vpn.tunnel.api.TunnelEngine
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
        assertEquals(40001, status.active.value?.localPort)
        wrapped.stop()
        assertEquals(1, engine.stopped)
        assertEquals(1, relays.closed)
        assertNull(status.active.value)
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
