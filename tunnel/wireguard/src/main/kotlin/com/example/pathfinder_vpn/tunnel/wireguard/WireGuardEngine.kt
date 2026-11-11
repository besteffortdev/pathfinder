package com.example.pathfinder_vpn.tunnel.wireguard

import android.content.Context
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.SecretRef
import com.example.pathfinder_vpn.core.secrets.SecretStore
import com.example.pathfinder_vpn.tunnel.api.EngineState
import com.example.pathfinder_vpn.tunnel.api.EngineStats
import com.example.pathfinder_vpn.tunnel.api.ProtocolKey
import com.example.pathfinder_vpn.tunnel.api.TunConfig
import com.example.pathfinder_vpn.tunnel.api.TunFdProvider
import com.example.pathfinder_vpn.tunnel.api.TunnelEngine
import com.example.pathfinder_vpn.tunnel.api.WireGuardKeys
import com.wireguard.crypto.Key
import com.wireguard.crypto.KeyFormatException
import com.wireguard.crypto.KeyPair
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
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
    @ApplicationContext private val context: Context,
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
        } catch (e: LinkageError) { // libwg-go.so missing for this ABI
            failed(e)
        }
    }

    override suspend fun stop() {
        withContext(NonCancellable + Dispatchers.IO) { turnOff() }
        _state.value = EngineState.Idle
    }

    override suspend fun statistics(): EngineStats? = withContext(Dispatchers.IO) {
        synchronized(this@WireGuardEngine) {
            if (handle == NO_TUNNEL) null else WgNative.config(handle)?.let(::parseStats)
        }
    }

    private suspend fun bringUp(profile: Profile, tun: TunFdProvider): TunConfig {
        val settings = profile.settings as? ProtocolSettings.WireGuard ?: error("Not a WireGuard profile")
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
        WgNative.load(context)
        // The service keeps its descriptor; wireguard-go owns (and closes) this duplicate.
        val tunFd = tun.establish(config).dup().detachFd()
        turnOn(tunFd, uapi, tun)
        return config
    }

    @Synchronized
    private fun turnOn(tunFd: Int, uapi: String, tun: TunFdProvider) {
        turnOffLocked()
        val started = WgNative.turnOn(INTERFACE_NAME, tunFd, uapi)
        check(started >= 0) { "wireguard-go could not start the tunnel (code $started)" }
        handle = started
        // Keep the encrypted UDP packets themselves out of the tunnel.
        tun.protect(WgNative.socketV4(started))
        tun.protect(WgNative.socketV6(started))
    }

    @Synchronized
    private fun turnOff() = turnOffLocked()

    private fun turnOffLocked() {
        if (handle == NO_TUNNEL) return
        WgNative.turnOff(handle)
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
    }
}

internal class LibWireGuardKeys @Inject constructor() : WireGuardKeys {
    override fun generatePrivateKey(): String = KeyPair().privateKey.toBase64()

    override fun publicKey(privateKey: String): String? = try {
        KeyPair(Key.fromBase64(privateKey)).publicKey.toBase64()
    } catch (_: KeyFormatException) {
        null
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
