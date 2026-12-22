package com.pathfinder.vpn.tunnel.transport

import com.pathfinder.vpn.core.model.ConnectionEvent
import com.pathfinder.vpn.core.model.Profile
import com.pathfinder.vpn.core.model.Protocol
import com.pathfinder.vpn.core.model.Transport
import com.pathfinder.vpn.core.model.TransportEndpoints
import com.pathfinder.vpn.core.model.label
import com.pathfinder.vpn.core.model.supportsTransport
import com.pathfinder.vpn.core.model.transportProblem
import com.pathfinder.vpn.core.secrets.SecretStore
import com.pathfinder.vpn.tunnel.api.EngineDecorator
import com.pathfinder.vpn.tunnel.api.EngineStats
import com.pathfinder.vpn.tunnel.api.Relay
import com.pathfinder.vpn.tunnel.api.RelayFactory
import com.pathfinder.vpn.tunnel.api.RelayStatusSource
import com.pathfinder.vpn.tunnel.api.TunFdProvider
import com.pathfinder.vpn.tunnel.api.TunnelEngine
import com.pathfinder.vpn.tunnel.api.untilTransportLoss
import com.pathfinder.vpn.tunnel.orchestrator.ConnectionRecorder
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred

/**
 * Runs [engine] through a relay when the profile has a transport: the relay starts first, the
 * engine gets the profile pointed at 127.0.0.1, and the relay stops after the engine. The
 * relayed profile keeps `network.transport`, so an engine can tell (IKEv2 sends from its NAT-T
 * port from the first packet).
 */
class TransportingEngine(
    private val engine: TunnelEngine,
    private val relays: RelayFactory,
    private val secrets: SecretStore,
    private val status: RelayStatusSource,
    private val log: ConnectionRecorder = ConnectionRecorder { _, _, _, _ -> },
) : TunnelEngine by engine {
    @Volatile private var relay: Relay? = null
    @Volatile override var transportLoss: Deferred<String>? = null
        private set
    @Volatile private var relayProfile: String? = null

    override suspend fun start(profile: Profile, tun: TunFdProvider): Result<Unit> {
        closeRelay()
        val transport = profile.network.transport ?: return engine.start(profile, tun)
        if (!profile.protocol.supportsTransport()) {
            return Result.failure(IllegalStateException("${profile.protocol.label()} can't go over a WebSocket"))
        }
        transportProblem(transport, profile.settings)?.let { return Result.failure(IllegalStateException(it)) }
        val relay = try {
            when (transport) {
                is Transport.WebSocket -> {
                    val mode = TransportEndpoints.mode(profile.settings, transport.mode)
                    if (mode == TransportEndpoints.Mode.TCP && profile.protocol != Protocol.OPENVPN) {
                        return Result.failure(IllegalStateException("${profile.protocol.label()} needs UDP. Set the WebSocket mode to Auto or UDP."))
                    }
                    relays.webSocket(
                        transport,
                        target = transport.target ?: TransportEndpoints.target(profile.settings)!!,
                        mode = mode,
                        credentials = transport.credentialsRef?.let {
                            secrets.get(it) ?: return Result.failure(IllegalStateException("The WebSocket relay's password is missing"))
                        },
                        protect = tun::protect,
                        resolve = tun::resolve,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(IllegalStateException(e.message ?: "The WebSocket relay did not start", e))
        }
        val lost = CompletableDeferred<String>()
        val reason = "WebSocket lost, restarting ${profile.protocol.label()}"
        if (!relay.requireStableSession { lost.complete(reason) }) {
            relay.close()
            return Result.failure(IllegalStateException("Could not monitor the WebSocket relay"))
        }
        transportLoss = lost
        this.relay = relay
        status.started(relay)
        relayProfile = profile.name
        log.record(ConnectionEvent.Kind.RELAY, profile.name, null, "through ${relay.server} to ${relay.target} over ${relay.mode}")
        val relayed = profile.copy(settings = TransportEndpoints.throughRelay(profile.settings, relay.localPort, relay.mode))
        return untilTransportLoss({ Result.failure(IllegalStateException(it)) }) {
            engine.start(relayed, tun)
        }.recoverCatching { error ->
            // The relay's own error explains an engine that never reached its server.
            val cause = relay.lastError().takeIf { it.isNotBlank() } ?: throw error
            throw IllegalStateException("${error.message} ($cause)", error)
        }
    }

    override suspend fun stop() {
        try {
            engine.stop()
        } finally {
            closeRelay()
        }
    }

    override suspend fun statistics(): EngineStats? = engine.statistics()

    private fun closeRelay() {
        relay?.let {
            val stats = runCatching { it.stats() }.getOrNull()
            it.close()
            status.stopped(it)
            // Only a relay that had trouble: a quiet one adds nothing to the connected/disconnected events.
            if (stats != null && (stats.connects > 1 || stats.failures > 0 || stats.refused > 0)) {
                val last = it.lastError().takeIf { e -> e.isNotBlank() }?.let { e -> "; last error: $e" }.orEmpty()
                val refused = if (stats.refused > 0) ", refused ${stats.refused} connections from other apps" else ""
                log.record(ConnectionEvent.Kind.RELAY, relayProfile, null, "relay closed after ${(stats.connects - 1).coerceAtLeast(0)} reconnects, ${stats.failures} failures$refused$last")
            }
        }
        relay = null
        transportLoss = null
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class TransportModule {
    @Binds
    abstract fun decorator(impl: TransportDecorator): EngineDecorator

    @Binds
    abstract fun relays(impl: GoRelayFactory): RelayFactory
}

class TransportDecorator @Inject constructor(
    private val relays: RelayFactory,
    private val secrets: SecretStore,
    private val status: RelayStatusSource,
    private val log: ConnectionRecorder,
) : EngineDecorator {
    override fun decorate(engine: TunnelEngine): TunnelEngine = TransportingEngine(engine, relays, secrets, status, log)
}
