package com.pathfinder.vpn.tunnel.wireguard

import com.pathfinder.vpn.core.model.Profile
import com.pathfinder.vpn.core.model.Protocol
import com.pathfinder.vpn.core.model.ProtocolSettings
import com.pathfinder.vpn.core.model.SecretRef
import com.pathfinder.vpn.core.model.TransportEndpoints
import com.pathfinder.vpn.core.secrets.SecretStore
import com.pathfinder.vpn.tunnel.api.EngineState
import com.pathfinder.vpn.tunnel.api.EngineStats
import com.pathfinder.vpn.tunnel.api.ProtocolKey
import com.pathfinder.vpn.tunnel.api.TunConfig
import com.pathfinder.vpn.tunnel.api.TunFdProvider
import com.pathfinder.vpn.tunnel.api.TunnelEngine
import com.pathfinder.vpn.tunnel.api.WireGuardKeys
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.UnknownHostException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** wireguard-go running on the tun that AppVpnService establishes. */
@Singleton
internal class WireGuardEngine @Inject constructor(
    private val secrets: SecretStore,
) : TunnelEngine {
    override val protocol = Protocol.WIREGUARD
    private val _state = MutableStateFlow<EngineState>(EngineState.Idle)
    override val state: StateFlow<EngineState> = _state.asStateFlow()

    private var handle = NO_TUNNEL // guarded by this

    override suspend fun start(profile: Profile, tun: TunFdProvider): Result<Unit> {
        _state.value = EngineState.Connecting
        return try {
            val config = withContext(Dispatchers.IO) { bringUp(profile, tun) }
            _state.value = EngineState.Connected(config)
            Result.success(Unit)
        } catch (e: CancellationException) {
            // The blocking native calls cannot be interrupted, so the tunnel may already be up.
            turnOff()
            _state.value = EngineState.Idle
            throw e
        } catch (e: Exception) {
            failed(e)
        } catch (e: LinkageError) { // libgojni.so missing for this ABI
            failed(e)
        }
    }

    override suspend fun stop() {
        withContext(NonCancellable + Dispatchers.IO) { turnOff() }
        _state.value = EngineState.Idle
    }

    override suspend fun statistics(): EngineStats? = withContext(Dispatchers.IO) {
        synchronized(this@WireGuardEngine) {
            if (handle == NO_TUNNEL) null else WgNative.wgGetConfig(handle)?.let(::parseStats)
        }
    }

    private suspend fun bringUp(profile: Profile, tun: TunFdProvider): TunConfig {
        val settings = profile.settings as? ProtocolSettings.WireGuard ?: error("Not a WireGuard profile")
        if (profile.network.transport != null) {
            check(settings.peers.isNotEmpty() && settings.peers.all {
                TransportEndpoints.hostPort(it.endpoint)?.first == TransportEndpoints.LOOPBACK
            }) { "WireGuard requires a local WebSocket relay for every peer" }
        }
        // Resolve endpoints before the tun exists, while DNS still uses the underlying network.
        val uapi = buildUapi(
            privateKey = secret(settings.privateKeyRef, "private key"),
            listenPort = settings.listenPort,
            peers = settings.peers.map { peer ->
                ResolvedPeer(
                    publicKey = peer.publicKey,
                    presharedKey = peer.presharedKeyRef?.let { secret(it, "preshared key") },
                    endpoint = resolve(peer.endpoint),
                    allowedIps = peer.allowedIps,
                    persistentKeepalive = peer.persistentKeepalive,
                )
            },
        )
        val config = settings.toTunConfig(profile.name)
        WgNative.load()
        // The service keeps its descriptor; wireguard-go owns (and closes) this duplicate.
        val tunFd = tun.establish(config).dup().detachFd()
        turnOn(tunFd, config.mtu ?: DEFAULT_MTU, uapi, tun)
        return config
    }

    @Synchronized
    private fun turnOn(tunFd: Int, mtu: Int, uapi: String, tun: TunFdProvider) {
        turnOffLocked()
        val started = WgNative.wgTurnOn(tunFd, mtu, uapi)
        check(started >= 0) { "wireguard-go could not start the tunnel (code $started)" }
        handle = started
        // Keep the encrypted UDP packets themselves out of the tunnel.
        tun.protect(WgNative.wgGetSocketV4(started))
        tun.protect(WgNative.wgGetSocketV6(started))
    }

    @Synchronized
    private fun turnOff() = turnOffLocked()

    private fun turnOffLocked() {
        if (handle == NO_TUNNEL) return
        WgNative.wgTurnOff(handle)
        handle = NO_TUNNEL
    }

    private fun failed(cause: Throwable): Result<Unit> {
        turnOff()
        _state.value = EngineState.Failed(cause.message ?: "WireGuard could not start")
        return Result.failure(cause)
    }

    private suspend fun secret(ref: SecretRef, what: String): String =
        secrets.get(ref) ?: error("The $what is missing from secure storage")

    /** Retries like the official client: with always-on at boot, DNS may not be up yet. */
    private suspend fun resolve(endpoint: String): String {
        val (host, port) = splitEndpoint(endpoint)
        repeat(DNS_ATTEMPTS) { attempt ->
            if (attempt > 0) delay(1_000)
            try {
                val addresses = InetAddress.getAllByName(host)
                return formatEndpoint(addresses.firstOrNull { it is Inet4Address } ?: addresses.first(), port)
            } catch (_: UnknownHostException) {
                // try again
            }
        }
        throw IOException("Could not resolve $host")
    }

    private companion object {
        const val NO_TUNNEL = -1
        const val INTERFACE_NAME = "pathfinder"
        const val DNS_ATTEMPTS = 10
        const val DEFAULT_MTU = 1280
    }
}

/** Curve25519 from libgojni (Go's x/crypto). */
internal class LibWireGuardKeys @Inject constructor() : WireGuardKeys {
    override fun generatePrivateKey(): String {
        WgNative.load()
        return WgNative.wgGeneratePrivateKey() ?: error("No random source for a key")
    }

    override fun publicKey(privateKey: String): String? {
        WgNative.load()
        return WgNative.wgPublicKey(privateKey)
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class WireGuardModule {
    @Binds
    @IntoMap
    @ProtocolKey(Protocol.WIREGUARD)
    abstract fun engine(impl: WireGuardEngine): TunnelEngine

    @Binds
    abstract fun keys(impl: LibWireGuardKeys): WireGuardKeys
}
