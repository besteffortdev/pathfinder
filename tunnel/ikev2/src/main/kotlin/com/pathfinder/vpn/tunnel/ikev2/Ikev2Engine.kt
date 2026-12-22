package com.pathfinder.vpn.tunnel.ikev2

import android.content.Context
import android.util.Log
import com.pathfinder.vpn.core.certs.CertStore
import com.pathfinder.vpn.core.certs.ClientCredential
import com.pathfinder.vpn.core.model.Profile
import com.pathfinder.vpn.core.model.Protocol
import com.pathfinder.vpn.core.model.ProtocolSettings
import com.pathfinder.vpn.core.model.ProtocolSettings.Ikev2.Auth
import com.pathfinder.vpn.core.model.SecretRef
import com.pathfinder.vpn.core.model.TransportEndpoints
import com.pathfinder.vpn.core.model.VpnEdition
import com.pathfinder.vpn.core.secrets.SecretStore
import com.pathfinder.vpn.tunnel.api.EngineFiles
import com.pathfinder.vpn.tunnel.api.EngineState
import com.pathfinder.vpn.tunnel.api.EngineStats
import com.pathfinder.vpn.tunnel.api.ProtocolKey
import com.pathfinder.vpn.tunnel.api.TunConfig
import com.pathfinder.vpn.tunnel.api.TunFdProvider
import com.pathfinder.vpn.tunnel.api.TunnelEngine
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import java.io.File
import java.io.IOException
import java.security.PrivateKey
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.strongswan.android.logic.CharonVpnService

/**
 * IKEv2/IPsec with strongSwan's charon, in-process: libandroidbridge runs the IKE daemon and
 * userspace IPsec (libipsec) on the tun, and calls back through [CharonVpnService] for the tun,
 * socket protection, CA certificates and the KeyChain client key. charon is a process-wide
 * singleton, so one connection at a time.
 */
@Singleton
internal class Ikev2Engine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val secrets: SecretStore,
    private val certs: CertStore,
    private val edition: VpnEdition,
) : TunnelEngine {
    override val protocol = Protocol.IKEV2
    private val _state = MutableStateFlow<EngineState>(EngineState.Idle)
    override val state: StateFlow<EngineState> = _state.asStateFlow()

    private var run: Run? = null // guarded by this

    override suspend fun start(profile: Profile, tun: TunFdProvider): Result<Unit> {
        stop()
        _state.value = EngineState.Connecting
        return try {
            edition.rejection(profile)?.let { error(it) }
            val settings = profile.settings as? ProtocolSettings.Ikev2 ?: error("Not an IKEv2 profile")
            if (profile.network.transport != null) {
                check(settings.server == TransportEndpoints.LOOPBACK && !settings.mobike) {
                    "IPsec needs a local WebSocket relay with MOBIKE disabled"
                }
            }
            val next = prepare(profile, settings, tun)
            synchronized(this) { run = next }
            val config = next.connect()
            _state.value = EngineState.Connected(config)
            Result.success(Unit)
        } catch (e: CancellationException) {
            stop()
            throw e
        } catch (e: Exception) {
            stop()
            _state.value = EngineState.Failed(e.message ?: "IKEv2 could not start")
            Result.failure(e)
        }
    }

    override suspend fun stop() {
        val old = synchronized(this) { run.also { run = null } } ?: return
        withContext(NonCancellable + Dispatchers.IO) { old.close() }
        _state.value = EngineState.Idle
    }

    override suspend fun statistics(): EngineStats? = synchronized(this) { run }?.stats()

    override suspend fun algorithms(): List<String> {
        val current = synchronized(this) { run } ?: return emptyList()
        val names = withContext(Dispatchers.IO) { current.algorithms() }
        return if (synchronized(this) { run === current }) names else emptyList()
    }

    private suspend fun prepare(profile: Profile, settings: ProtocolSettings.Ikev2, tun: TunFdProvider): Run {
        val auth = settings.auth
        val password = when (auth) {
            is Auth.EapMschapv2 -> secret(auth.passwordRef, "password")
            is Auth.EapMd5 -> secret(auth.passwordRef, "password")
            is Auth.CertificateAndEap -> secret(auth.passwordRef, "password")
            else -> null
        }
        val psk = (auth as? Auth.Psk)?.let { secret(it.pskRef, "pre-shared key") }
        val clientCert = when (auth) {
            is Auth.EapTls -> auth.clientCert
            is Auth.Certificate -> auth.clientCert
            is Auth.CertificateAndEap -> auth.clientCert
            else -> null
        }
        val credential = clientCert?.let { certs.load(it) }
        val trusted = withContext(Dispatchers.IO) { TrustAnchors.load(settings.serverCa) }
        val learned = KeMemory(context, profile.id)
        val config = Ikev2Config.build(
            settings, profile.network.mtu, password, psk,
            relayed = profile.network.transport != null, keMethod = learned.read(),
            strict = edition == VpnEdition.ENTERPRISE_PILOT,
        )
        return Run(profile.name, config, settings.server, credential, trusted, tun, learned)
    }

    private suspend fun secret(ref: SecretRef, what: String): String =
        secrets.get(ref) ?: error("The $what is missing from secure storage")

    private fun report(from: Run, state: EngineState) {
        if (synchronized(this) { run === from }) _state.value = state
    }

    /** One charon instance, from initializeCharon to deinitializeCharon. */
    private inner class Run(
        private val name: String,
        private val config: String,
        private val server: String,
        private val credential: ClientCredential?,
        private val trusted: List<ByteArray>,
        private val tun: TunFdProvider,
        private val learned: KeMemory,
    ) : CharonVpnService.Host {
        private val connected = CompletableDeferred<TunConfig>()
        private val service = CharonVpnService(context, this)
        @Volatile private var initialized = false
        @Volatile private var closing = false
        @Volatile private var up = false
        @Volatile private var aliveAt: Instant? = null
        @Volatile private var current: TunConfig? = null
        @Volatile private var freshLog = false

        fun algorithms(): List<String> =
            if (up && freshLog) selectedAlgorithms(File(context.cacheDir, LOG_FILE)) else emptyList()

        fun stats(): EngineStats? {
            if (!connected.isCompleted) return null
            // charon runs DPD and re-establishes the IKE_SA itself: alive while the CHILD_SA is up.
            return EngineStats(0, 0, if (up) Instant.now() else aliveAt)
        }

        suspend fun connect(): TunConfig {
            withContext(Dispatchers.IO) {
                loadLibrary()
                val log = File(context.cacheDir, LOG_FILE)
                freshLog = !log.exists() || log.delete()
                // IPv6 for the IKE socket only when the server is an IPv6 literal (as upstream: off by default).
                val ipv6 = ':' in server
                if (!service.initializeCharon(CharonVpnService.BuilderAdapter(this@Run), log.path, context.filesDir.path, false, ipv6)) {
                    throw IOException("The IKEv2 service could not start")
                }
                initialized = true
                service.initiate(config)
            }
            return connected.await()
        }

        override fun status(code: Int) {
            when (code) {
                CharonVpnService.STATE_CHILD_STATE_UP -> {
                    up = true
                    aliveAt = Instant.now()
                    val config = current ?: return
                    if (!connected.complete(config)) report(this, EngineState.Connected(config))
                }
                in CharonVpnService.STATE_KE_METHOD + 1..CharonVpnService.STATE_KE_METHOD + 0xFFFF -> learned.write(code - CharonVpnService.STATE_KE_METHOD)
                CharonVpnService.STATE_CHILD_STATE_DOWN -> {
                    if (up) aliveAt = Instant.now()
                    up = false
                }
                else -> finish(message(code))
            }
        }

        override fun protect(fd: Int): Boolean = tun.protect(fd)

        override fun trustedCertificates(): List<ByteArray> = trusted

        override fun userCertificate(): List<ByteArray>? = credential?.chain?.map { it.encoded }

        override fun userKey(): PrivateKey? = credential?.privateKey

        override fun establish(tun: CharonVpnService.Tun): Int {
            if (closing) return -1
            val config = TunConfig(
                sessionName = name,
                addresses = tun.addresses,
                routes = tun.routes,
                dnsServers = tun.dnsServers,
                mtu = tun.mtu,
                sinkDns = tun.sinkDns,
            )
            return try {
                // The provider keeps its descriptor; charon gets and closes its own copy.
                val fd = this.tun.establish(config).dup().detachFd()
                if (!tun.sinkDns || current == null) current = config
                fd
            } catch (e: Exception) { // consent revoked, or the service is gone
                Log.w(LOG_TAG, "establishing the tun failed: ${e.message}")
                -1
            }
        }

        /** The first reason wins: before the CHILD_SA is up it fails start(), afterwards the engine state. */
        private fun finish(reason: String) {
            if (closing) return
            up = false
            if (!connected.completeExceptionally(IOException(reason))) report(this, EngineState.Failed(reason))
        }

        fun close() {
            closing = true
            if (initialized) service.deinitializeCharon() // closes the IKE_SA, the sockets and charon's tun copy
            initialized = false
            connected.completeExceptionally(IOException("Stopped"))
        }
    }

    private fun message(code: Int) = when (code) {
        CharonVpnService.STATE_AUTH_ERROR -> "Authentication failed: check the user name, password, key or certificate"
        CharonVpnService.STATE_PEER_AUTH_ERROR -> "The server could not be verified: check its CA certificate and identity"
        CharonVpnService.STATE_LOOKUP_ERROR -> "The server name could not be resolved"
        CharonVpnService.STATE_UNREACHABLE_ERROR -> "The server did not answer"
        CharonVpnService.STATE_CERTIFICATE_UNAVAILABLE -> "The client certificate is not available"
        CharonVpnService.STATE_PROPOSAL_ERROR ->
            "The server accepted none of the offered algorithms: check the IKE/ESP proposals and the post-quantum setting"
        else -> "The IKEv2 connection failed"
    }

    private companion object {
        const val LOG_TAG = "Ikev2Engine"
        /** charon's file log (level 1: no secrets); it also logs to logcat with the tag "charon". */
        const val LOG_FILE = "charon.log"

        @Volatile var loaded = false

        fun loadLibrary() {
            if (loaded) return
            synchronized(this) {
                if (loaded) return
                try {
                    System.loadLibrary("androidbridge") // loads libstrongswan, libipsec and libcharon too
                } catch (e: UnsatisfiedLinkError) {
                    throw IOException("This build has no IKEv2 engine (${e.message})")
                }
                loaded = true
            }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class Ikev2Module {
    @Binds
    @IntoMap
    @ProtocolKey(Protocol.IKEV2)
    abstract fun engine(impl: Ikev2Engine): TunnelEngine
}

/** Remembers the KE method the server chose (IANA number) so the next connection offers it first and skips INVALID_KE_PAYLOAD. */
internal class KeMemory(context: Context, profileId: String) {
    private val file = File(EngineFiles.dir(context, "ikev2", profileId), "ke_method")

    fun read(): Int? = runCatching { file.readText().trim().toInt() }.getOrNull()?.takeIf { it in 1..0xFFFF }

    fun write(method: Int) {
        if (method == read()) return
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(method.toString())
        }.onFailure { Log.w("Ikev2Engine", "could not keep the key exchange method: ${it.message}") }
    }
}
