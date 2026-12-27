package com.pathfinder.vpn.tunnel.openconnect

import android.content.Context
import android.util.Base64
import android.util.Log
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import com.pathfinder.vpn.core.model.Profile
import com.pathfinder.vpn.core.model.Protocol
import com.pathfinder.vpn.core.model.ProtocolSettings
import com.pathfinder.vpn.core.model.SecretRef
import com.pathfinder.vpn.core.model.ServerCertPin
import com.pathfinder.vpn.core.secrets.SecretStore
import com.pathfinder.vpn.tunnel.api.EngineState
import com.pathfinder.vpn.tunnel.api.EngineStats
import com.pathfinder.vpn.tunnel.api.ProtocolKey
import com.pathfinder.vpn.tunnel.api.SignInPrompts
import com.pathfinder.vpn.tunnel.api.SignInRequest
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
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.infradead.libopenconnect.LibOpenConnect

/**
 * SSL VPNs (Cisco AnyConnect/ocserv, Fortinet, GlobalProtect, Pulse, F5, Array) with
 * libopenconnect, in-process. Each connection runs on its own thread: the JNI binding keeps the
 * thread that created the library context, so login, the tunnel and teardown all happen there;
 * only cancel() and requestStats() come from other threads.
 */
@Singleton
internal class SslVpnEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val secrets: SecretStore,
    private val prompts: SignInPrompts,
) : TunnelEngine {
    override val protocol = Protocol.SSL_VPN
    private val _state = MutableStateFlow<EngineState>(EngineState.Idle)
    override val state: StateFlow<EngineState> = _state.asStateFlow()

    private var run: Run? = null // guarded by this

    override suspend fun start(profile: Profile, tun: TunFdProvider): Result<Unit> {
        stop()
        _state.value = EngineState.Connecting
        return try {
            val settings = profile.settings as? ProtocolSettings.SslVpn ?: error("Not an SSL VPN profile")
            // OpenConnect reads keys from files only; the credential store never lets them out.
            if (settings.clientCert != null && settings.clientPkcs12Ref == null) {
                error("SSL VPN can't use certificates from the Android credential store: add the certificate to the profile as a PKCS#12 file (Edit)")
            }
            // OpenConnect accepts any prefix of a fingerprint; only a complete one is a pin.
            settings.serverCertPin?.let { require(ServerCertPin.isValid(it)) { "The server certificate pin is not a complete fingerprint: $it" } }
            val username = settings.usernameRef?.let { secret(it, "user name") }
            val password = settings.passwordRef?.let { secret(it, "password") }
            val certificate = settings.clientPkcs12Ref?.let {
                ClientCertificate(Base64.decode(secret(it, "client certificate"), Base64.DEFAULT), settings.clientPkcs12PasswordRef?.let { ref -> secret(ref, "certificate password") })
            }
            val caFile = withContext(Dispatchers.IO) {
                loadLibrary()
                // With a pin nothing is trusted, so every certificate reaches the pin check (onValidatePeerCert).
                if (settings.serverCertPin != null) null else writeTrustBundle(androidCas())
            }
            val next = Run(profile.name, settings, username, password, certificate, caFile, tun)
            synchronized(this) { run = next }
            val config = next.connect()
            _state.value = EngineState.Connected(config)
            Result.success(Unit)
        } catch (e: CancellationException) {
            stop()
            throw e
        } catch (e: Exception) {
            stop()
            _state.value = EngineState.Failed(e.message ?: "The SSL VPN could not start")
            Result.failure(e)
        }
    }

    override suspend fun stop() {
        val old = synchronized(this) { run.also { run = null } } ?: return
        withContext(NonCancellable + Dispatchers.IO) { old.close() }
        _state.value = EngineState.Idle
    }

    override suspend fun statistics(): EngineStats? = synchronized(this) { run }?.stats()

    private suspend fun secret(ref: SecretRef, what: String): String =
        secrets.get(ref) ?: error("The $what is missing from secure storage")

    private fun report(from: Run, state: EngineState) {
        if (synchronized(this) { run === from }) _state.value = state
    }

    /** System and user CAs (AndroidCAStore) as one PEM file for OpenSSL. */
    private fun androidCas(): List<X509Certificate> {
        val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        return store.aliases().toList().mapNotNull { store.getCertificate(it) as? X509Certificate }
    }

    private fun writeTrustBundle(certs: List<X509Certificate>): File {
        val file = File(context.noBackupFilesDir, CA_FILE)
        file.writeText(certs.joinToString("") { cert ->
            "-----BEGIN CERTIFICATE-----\n" + Base64.encodeToString(cert.encoded, Base64.DEFAULT) + "-----END CERTIFICATE-----\n"
        })
        return file
    }

    /** A PKCS#12 file with the client certificate and its key. */
    private class ClientCertificate(val pkcs12: ByteArray, val password: String?)

    /** One OpenConnect session on its own thread, from the login to the end of the main loop. */
    private inner class Run(
        private val name: String,
        private val settings: ProtocolSettings.SslVpn,
        username: String?,
        password: String?,
        private val certificate: ClientCertificate?,
        private val caFile: File?,
        private val tun: TunFdProvider,
    ) {
        private val forms = AuthFormFiller(name, username, password, settings.group) { form ->
            waitForUser(FORM_WAIT_MS) { prompts.ask(form) }
        }
        private val connected = CompletableDeferred<TunConfig>()
        private val thread = Thread(::session, "openconnect")
        private val lock = Any()
        private var client: Client? = null // guarded by lock; set while the library context exists
        private var cancelled = false // guarded by lock
        /** The user's answer being waited for, cancelled by close(). Guarded by lock. */
        private var prompt: Job? = null
        /** Keeps an external-browser sign-in on screen until the login ends. */
        private val loginDone = CompletableDeferred<Unit>()
        private val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        @Volatile private var webFailure: String? = null
        /** The client certificate as an in-memory file for OpenSSL; open for the whole session (reconnects read it again). */
        private var certificateFd: ParcelFileDescriptor? = null
        @Volatile private var closing = false
        @Volatile private var up = false
        @Volatile private var lastError: String? = null
        /** Why the server certificate was refused; OpenConnect reports more generic errors after it. */
        @Volatile private var certError: String? = null
        @Volatile private var rx = 0L
        @Volatile private var tx = 0L

        suspend fun connect(): TunConfig {
            thread.start()
            return connected.await()
        }

        fun stats(): EngineStats? {
            if (!connected.isCompleted) return null
            synchronized(lock) { client?.requestStats() } // answered on the session thread (onStatsUpdate)
            // OpenConnect runs dead peer detection and reconnects itself: alive until it reports a loss, so a
            // group can move on long before its main loop gives up.
            return EngineStats(rx, tx, if (up) Instant.now() else null)
        }

        fun close() {
            closing = true
            synchronized(lock) {
                cancelled = true
                prompt?.cancel()
                client?.cancel()
            }
            background.cancel()
            thread.join(STOP_WAIT_MS) // a DNS lookup cannot be cancelled; the thread then ends on its own
            connected.completeExceptionally(IOException("Stopped"))
        }

        /** Runs [block] (a question to the user) on the session thread and waits up to [timeoutMs]; null on timeout or stop. */
        private fun <T> waitForUser(timeoutMs: Long, block: suspend () -> T): T? = runBlocking {
            val job = async { withTimeoutOrNull(timeoutMs) { block() } }
            synchronized(lock) { if (cancelled) job.cancel() else prompt = job }
            try {
                job.await()
            } catch (_: CancellationException) {
                null
            } finally {
                synchronized(lock) { prompt = null }
            }
        }

        /** OpenConnect asks for a web sign-in (SSO): in the app's browser, or the user's ([external]). */
        fun openWebview(oc: Client, uri: String, external: Boolean): Int {
            if (closing) return SsoBridge.ECANCELED
            val web = SignInRequest.Web(name, uri, external)
            if (external) {
                // OpenConnect waits on a local port for the browser to hand back the token.
                background.launch { prompts.show(web) { loginDone.await() } }
                return 0
            }
            val result = waitForUser(WEB_WAIT_MS) {
                prompts.show(web) {
                    for (page in web.pages) {
                        val cookies = page.cookies.flatMap { listOf(it.first, it.second) }.toTypedArray()
                        val headers = page.headers.flatMap { listOf(it.first, it.second) }.toTypedArray()
                        val done = SsoBridge.loadChanged(oc, page.url, cookies, headers)
                        if (done != SsoBridge.EAGAIN) return@show done
                    }
                    SsoBridge.ECANCELED
                }
            }
            if (result != 0) webFailure = if (result == null || result == SsoBridge.ECANCELED) "Web sign-in cancelled" else "Web sign-in failed"
            return result ?: SsoBridge.ECANCELED
        }

        /** An in-memory copy of the PKCS#12 file, readable through /proc/self/fd while the session lasts. */
        private fun certificatePath(cert: ClientCertificate): String {
            val memfd = Os.memfd_create("openconnect-cert", 0)
            try {
                var written = 0
                while (written < cert.pkcs12.size) written += Os.write(memfd, cert.pkcs12, written, cert.pkcs12.size - written)
                Os.lseek(memfd, 0, OsConstants.SEEK_SET)
                val fd = ParcelFileDescriptor.dup(memfd)
                certificateFd = fd
                return "/proc/self/fd/${fd.fd}"
            } finally {
                Os.close(memfd)
            }
        }

        private fun session() {
            val oc = try {
                Client()
            } catch (e: Throwable) {
                finish("The SSL VPN engine could not start (${e.message})")
                return
            }
            synchronized(lock) {
                if (cancelled) {
                    oc.destroy()
                    return
                }
                client = oc
            }
            try {
                finish(run(oc))
            } catch (e: Exception) {
                finish(e.message ?: "The SSL VPN failed")
            } finally {
                synchronized(lock) { client = null }
                loginDone.complete(Unit)
                oc.destroy()
                certificateFd?.close()
                certificateFd = null
            }
        }

        /** Login, tunnel, main loop; returns why it ended. */
        private fun run(oc: Client): String {
            oc.setLogLevel(LibOpenConnect.PRG_INFO) // PRG_DEBUG would log HTTP bodies, with passwords
            oc.setSystemTrust(false) // OpenSSL's default paths do not exist on Android
            caFile?.let { oc.setCAFile(it.path) }
            if (oc.setProtocol(SslVpnNames.protocol(settings.flavor)) != 0) return "This SSL VPN type is not available"
            if (oc.parseURL(SslVpnNames.url(settings.server)) != 0) return "The server address is not valid"
            SsoBridge.enable(oc)
            certificate?.let {
                if (oc.setClientCert(certificatePath(it), null) != 0) return "The client certificate could not be loaded"
                it.password?.let(oc::setKeyPassword)
            }
            val login = oc.obtainCookie()
            loginDone.complete(Unit)
            if (login != 0) return certError ?: forms.failure ?: webFailure ?: lastError ?: "Sign-in failed"
            if (closing) return "Stopped"
            if (oc.makeCSTPConnection() != 0) return lastError ?: "The tunnel could not be opened"
            // UDP (DTLS, or ESP for GlobalProtect/Pulse) when the server offers it, else TLS only.
            if (oc.setupDTLS(DTLS_ATTEMPT_PERIOD_S) != 0) Log.i(LOG_TAG, "no UDP channel, using TLS only")
            oc.mainloop(RECONNECT_TIMEOUT_S, LibOpenConnect.RECONNECT_INTERVAL_MIN)
            return lastError ?: "The SSL VPN connection ended"
        }

        /** The first reason wins: before the tun is up it fails start(), afterwards the engine state. */
        private fun finish(reason: String) {
            up = false
            if (closing) return
            if (!connected.completeExceptionally(IOException(reason))) report(this, EngineState.Failed(reason))
        }

        private inner class Client : LibOpenConnect(USER_AGENT) {
            override fun onProcessAuthForm(authForm: AuthForm): Int =
                if (closing) OC_FORM_RESULT_CANCELLED else forms.fill(authForm)

            /** Called by jni_sso.c on this thread; never throws (the exception would be swallowed there). */
            @Suppress("unused")
            fun onOpenWebview(uri: String?, external: Boolean): Int = try {
                if (uri == null) SsoBridge.ECANCELED else openWebview(this, uri, external)
            } catch (e: Exception) {
                Log.w(LOG_TAG, "web sign-in failed: ${e.message}")
                SsoBridge.ECANCELED
            }

            override fun onProgress(level: Int, msg: String) {
                val text = msg.trimEnd()
                if (reportsLoss(text)) up = false // until onReconnected
                if (level == PRG_ERR) {
                    lastError = text
                    Log.w(OC_TAG, text)
                } else {
                    Log.i(OC_TAG, text)
                }
            }

            override fun onValidatePeerCert(msg: String): Int {
                val pin = settings.serverCertPin
                if (pin != null && checkPeerCertHash(pin) == 0) return 0 // 0 = match
                val reason = msg.trim().ifEmpty { "not trusted" }
                certError = if (pin != null) {
                    "The server certificate does not match the pinned one (it is ${peerCertHash})"
                } else {
                    "The server certificate is not trusted: $reason. Pin it with ${peerCertHash} or install its CA"
                }
                return 1
            }

            override fun onProtectSocket(fd: Int) {
                if (!tun.protect(fd)) Log.w(LOG_TAG, "could not protect socket $fd")
            }

            override fun onStatsUpdate(stats: VPNStats) {
                rx = stats.rxBytes
                tx = stats.txBytes
            }

            override fun onSetupTun() {
                if (closing) return
                try {
                    val config = IpInfoMapper.map(name, ipInfo)
                    // The provider keeps its descriptor; OpenConnect gets and closes its own copy.
                    val fd = tun.establish(config).dup().detachFd()
                    if (setupTunFD(fd) != 0) error("OpenConnect did not accept the tun")
                    up = true
                    lastError = null // a later end of the session reports its own reason
                    if (!connected.complete(config)) report(this@Run, EngineState.Connected(config))
                } catch (e: Exception) { // consent revoked, the service is gone, or no address
                    lastError = e.message ?: "The tun could not be set up"
                    Log.w(LOG_TAG, "setting up the tun failed: ${e.message}")
                    cancel()
                }
            }

            override fun onReconnected() {
                up = true
            }
        }
    }

    internal companion object {
        /** OpenConnect's log line says the session is lost; it has no callback for that. A dead UDP channel only falls back to TLS. */
        fun reportsLoss(message: String): Boolean =
            message.startsWith("sleep ") && "remaining timeout" in message ||
                message.endsWith("Dead Peer Detection detected dead peer!") && !message.startsWith("DTLS")

        private const val LOG_TAG = "SslVpnEngine"
        /** libopenconnect's own messages (PRG_INFO and PRG_ERR: no secrets). */
        const val OC_TAG = "openconnect"
        const val CA_FILE = "openconnect-ca.pem"
        /** As the openconnect command line (the library appends its version). */
        const val USER_AGENT = "Open AnyConnect VPN Agent"
        const val DTLS_ATTEMPT_PERIOD_S = 60
        /** How long OpenConnect keeps reconnecting a lost session before the main loop gives up. */
        const val RECONNECT_TIMEOUT_S = 300
        const val STOP_WAIT_MS = 5_000L
        /** How long a login form or a web sign-in waits for the user. */
        const val FORM_WAIT_MS = 180_000L
        const val WEB_WAIT_MS = 600_000L
        @Volatile var loaded = false

        fun loadLibrary() {
            if (loaded) return
            synchronized(this) {
                if (loaded) return
                try {
                    System.loadLibrary("openconnect")
                } catch (e: UnsatisfiedLinkError) {
                    throw IOException("This build has no SSL VPN engine (${e.message})")
                }
                loaded = true
            }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class SslVpnModule {
    @Binds
    @IntoMap
    @ProtocolKey(Protocol.SSL_VPN)
    abstract fun engine(impl: SslVpnEngine): TunnelEngine
}
