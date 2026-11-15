package com.example.pathfinder_vpn.tunnel.tailscale

import android.content.Context
import android.util.Log
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.secrets.SecretStore
import com.example.pathfinder_vpn.tunnel.api.EngineFiles
import com.example.pathfinder_vpn.tunnel.api.EngineState
import com.example.pathfinder_vpn.tunnel.api.EngineStats
import com.example.pathfinder_vpn.tunnel.api.ProtocolKey
import com.example.pathfinder_vpn.tunnel.api.SignInPrompts
import com.example.pathfinder_vpn.tunnel.api.SignInRequest
import com.example.pathfinder_vpn.tunnel.api.TunConfig
import com.example.pathfinder_vpn.tunnel.api.TunFdProvider
import com.example.pathfinder_vpn.tunnel.api.TunnelEngine
import com.example.pathfinder_vpn.tunnel.golib.libtailscale.IPNService
import com.example.pathfinder_vpn.tunnel.golib.libtailscale.Libtailscale
import com.example.pathfinder_vpn.tunnel.golib.libtailscale.NotificationManager
import com.example.pathfinder_vpn.tunnel.golib.libtailscale.ParcelFileDescriptor as TsFd
import com.example.pathfinder_vpn.tunnel.golib.libtailscale.VPNServiceBuilder
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * A tailnet (design 6.6) through Tailscale's Android backend in libgojni.so. The backend is
 * shared by every Tailscale profile: a session switches it to the profile's login, sets
 * WantRunning and hands it this session as its VpnService ([IPNService]); Tailscale builds the
 * tun through it whenever routes or DNS change.
 */
@Singleton
internal class TailscaleEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val backend: TailscaleBackend,
    private val secrets: SecretStore,
    private val prompts: SignInPrompts,
) : TunnelEngine {
    override val protocol = Protocol.TAILSCALE
    private val _state = MutableStateFlow<EngineState>(EngineState.Idle)
    override val state: StateFlow<EngineState> = _state.asStateFlow()

    private var run: Run? = null // guarded by this

    override suspend fun start(profile: Profile, tun: TunFdProvider): Result<Unit> {
        stop()
        _state.value = EngineState.Connecting
        return try {
            val settings = profile.settings as? ProtocolSettings.Tailscale ?: error("Not a Tailscale profile")
            val authKey = settings.authKeyRef?.let { secrets.get(it) ?: error("The auth key is missing from secure storage") }
            val next = Run(profile, settings, authKey, tun)
            synchronized(this) { run = next }
            val config = next.connect()
            _state.value = EngineState.Connected(config)
            Result.success(Unit)
        } catch (e: CancellationException) {
            stop()
            throw e
        } catch (e: Exception) {
            stop()
            _state.value = EngineState.Failed(e.message ?: "Tailscale could not start")
            Result.failure(e)
        } catch (e: LinkageError) { // libgojni.so missing for this ABI
            stop()
            _state.value = EngineState.Failed("Tailscale is not available on this device (${e.message})")
            Result.failure(IOException(e))
        }
    }

    override suspend fun stop() {
        val old = synchronized(this) { run.also { run = null } } ?: return
        withContext(NonCancellable + Dispatchers.IO) { old.close() }
        _state.value = EngineState.Idle
    }

    /** No handshake to report: a mesh has many peers. Health is the session itself, or a probe. */
    override suspend fun statistics(): EngineStats? = null

    private fun report(from: Run, state: EngineState) {
        if (synchronized(this) { run === from }) _state.value = state
    }

    /** One session, from switching the backend to this profile's login to WantRunning off. */
    private inner class Run(
        private val profile: Profile,
        private val settings: ProtocolSettings.Tailscale,
        private val authKey: String?,
        private val tun: TunFdProvider,
    ) {
        private val runId = UUID.randomUUID().toString()
        private val idFile = File(EngineFiles.dir(context, ENGINE, profile.id), PROFILE_FILE)
        private val hostname = settings.deviceName?.trim().orEmpty()
        private val connected = CompletableDeferred<TunConfig>()
        private val loginDone = CompletableDeferred<Unit>()
        private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        @Volatile private var current: TunConfig? = null
        @Volatile private var running = false
        @Volatile private var closing = false
        @Volatile private var loginStarted = false
        @Volatile private var signInUrl: String? = null
        private var locked = false
        private var began = false
        private var vpnRequested = false
        private var watcher: NotificationManager? = null

        private val service = object : IPNService {
            override fun id() = runId
            override fun protect(fd: Int) = tun.protect(fd)
            override fun newBuilder(): VPNServiceBuilder = Builder()
            override fun close() = Unit
            override fun disconnectVPN() = fail("Tailscale could not set up the tunnel")
            override fun updateVpnStatus(p0: Boolean) = Unit
        }

        private inner class Builder : VPNServiceBuilder {
            private val collected = TailscaleTun()
            override fun setMTU(p0: Int) = collected.setMtu(p0)
            override fun addAddress(p0: String, p1: Int) = collected.addAddress(p0, p1)
            override fun addRoute(p0: String, p1: Int) = collected.addRoute(p0, p1)
            override fun excludeRoute(p0: String, p1: Int) = collected.excludeRoute(p0, p1)
            override fun addDNSServer(p0: String) = collected.addDnsServer(p0)
            override fun addSearchDomain(p0: String) = collected.addSearchDomain(p0)

            override fun establish(): TsFd {
                if (closing) throw IOException("Stopped")
                val config = collected.config(profile.name)
                // Tailscale owns its descriptor (it closes the old one when it builds a new tun).
                val fd = tun.establish(config).dup().detachFd()
                current = config
                if (running && !connected.complete(config)) report(this@Run, EngineState.Connected(config))
                return object : TsFd {
                    override fun detach() = fd
                }
            }
        }

        suspend fun connect(): TunConfig {
            backend.lock.lock()
            locked = true
            withContext(Dispatchers.IO) { begin() }
            return connected.await()
        }

        private fun begin() {
            backend.app()
            began = true
            backend.prune(EngineFiles.saved(context, ENGINE, PROFILE_FILE).map { it.readText().trim() }.toSet())
            val wanted = idFile.takeIf { it.isFile }?.readText()?.trim().orEmpty()
            val saved = backend.profiles().firstOrNull { wanted.isNotEmpty() && it.optString("ID") == wanted }
            // A new login: none yet, or the profile now names another control server.
            val fresh = saved == null || sameServer(saved.optString("ControlURL"), settings.controlUrl).not()
            if (fresh) {
                if (saved != null) runCatching { backend.api("DELETE", "profiles/$wanted") }
                idFile.delete()
                backend.api("PUT", "profiles/")
                loginStarted = true
            } else if (backend.currentProfileId() != wanted) {
                backend.api("POST", "profiles/$wanted")
            }
            watcher = backend.watch(TailscaleBackend.NOTIFY_STATE, ::onNotify)
            Libtailscale.requestVPN(service)
            vpnRequested = true
            if (fresh) {
                Log.i(TAG, "${profile.name}: logging in${if (authKey != null) " with the auth key" else ""}")
                backend.login(settings.controlUrl, hostname, authKey)
            } else {
                backend.editPrefs(
                    JSONObject().put("WantRunning", true).put("WantRunningSet", true).put("Hostname", hostname).put("HostnameSet", true),
                )
            }
        }

        private fun onNotify(n: JSONObject) {
            if (closing) return
            n.text("ErrMessage")?.let {
                // While the user signs in, Tailscale retries a failed registration itself (an expired
                // link gives "410: auth path not found"); otherwise (a wrong auth key) fail at once.
                if (signInUrl != null) {
                    Log.w(TAG, "${profile.name}: $it")
                } else {
                    fail("Tailscale: $it")
                    return
                }
            }
            n.text("BrowseToURL")?.let(::showSignIn)
            if (n.present("LoginFinished")) loginDone.complete(Unit)
            if (n.present("State")) onState(n.optInt("State"))
        }

        private fun onState(state: Int) {
            when (state) {
                IpnState.NEEDS_LOGIN -> when {
                    connected.isCompleted -> fail("Signed out of Tailscale: the key expired or the device was removed")
                    !loginStarted -> {
                        // The saved login no longer works: sign in again with the browser.
                        loginStarted = true
                        background.launch {
                            runCatching { backend.login(settings.controlUrl, hostname, null) }.onFailure { fail(it.message ?: "Tailscale sign-in failed") }
                        }
                    }
                }
                IpnState.NEEDS_MACHINE_AUTH -> {
                    saveLogin()
                    fail("This device waits for approval in the Tailscale admin console")
                }
                IpnState.STARTING, IpnState.RUNNING -> {
                    saveLogin()
                    loginDone.complete(Unit)
                    if (state == IpnState.RUNNING && !running) {
                        running = true
                        Log.i(TAG, "${profile.name}: running")
                        current?.let(connected::complete)
                    }
                }
                IpnState.STOPPED -> if (connected.isCompleted) fail("Tailscale stopped")
            }
        }

        /** The browser sign-in: Tailscale waits for the control server to see it complete. */
        private fun showSignIn(url: String) {
            if (url == signInUrl) return
            signInUrl = url
            Log.i(TAG, "${profile.name}: sign-in needed")
            background.launch { prompts.show(SignInRequest.Web(profile.name, url, external = true)) { loginDone.await() } }
        }

        /** Remembers which login profile is this profile's, once Tailscale has given it an id. */
        private fun saveLogin() {
            if (idFile.isFile) return
            background.launch {
                runCatching {
                    val id = backend.currentProfileId()
                    if (id.isNotEmpty() && !closing) {
                        idFile.parentFile?.mkdirs()
                        idFile.writeText(id)
                    }
                }
            }
        }

        private fun fail(reason: String) {
            if (closing) return
            Log.w(TAG, "${profile.name}: $reason")
            connected.completeExceptionally(IOException(reason))
            report(this, EngineState.Failed(reason))
        }

        fun close() {
            closing = true
            loginDone.complete(Unit)
            connected.completeExceptionally(IOException("Stopped"))
            runCatching { watcher?.stop() }
            if (vpnRequested) runCatching { Libtailscale.serviceDisconnect(service) }
            if (began) runCatching { backend.editPrefs(JSONObject().put("WantRunning", false).put("WantRunningSet", true)) }
            background.cancel()
            if (locked) backend.lock.unlock()
        }
    }

    private fun sameServer(saved: String, wanted: String): Boolean {
        fun norm(url: String) = url.trim().trimEnd('/').ifEmpty { ProtocolSettings.Tailscale.DEFAULT_CONTROL_URL }.lowercase()
        return norm(saved) == norm(wanted)
    }

    private companion object {
        const val TAG = TailscaleBackend.TAG
    }
}

/** In each profile's (and pending sign-in's) EngineFiles folder: the id of its Tailscale login profile. */
internal const val PROFILE_FILE = "profile"

@Module
@InstallIn(SingletonComponent::class)
internal abstract class TailscaleModule {
    @Binds
    @IntoMap
    @ProtocolKey(Protocol.TAILSCALE)
    abstract fun engine(impl: TailscaleEngine): TunnelEngine
}
