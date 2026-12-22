package com.pathfinder.vpn.tunnel.openvpn

import android.content.Context
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.pathfinder.vpn.core.certs.CertStore
import com.pathfinder.vpn.core.certs.ClientCredential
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
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.security.Signature
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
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
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/**
 * OpenVPN 2.x (built from ics-openvpn's native tree as `libovpnexec.so`) running as a child
 * process. It is driven over its management interface: the app answers its requests for the
 * tun, for protecting sockets, for passwords and for KeyChain signatures (see [ManagementSession]).
 */
@Singleton
internal class OpenVpnEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val secrets: SecretStore,
    private val certs: CertStore,
) : TunnelEngine {
    override val protocol = Protocol.OPENVPN
    private val _state = MutableStateFlow<EngineState>(EngineState.Idle)
    override val state: StateFlow<EngineState> = _state.asStateFlow()

    private var run: Run? = null // guarded by this

    override suspend fun start(profile: Profile, tun: TunFdProvider): Result<Unit> {
        stop()
        _state.value = EngineState.Connecting
        return try {
            val settings = profile.settings as? ProtocolSettings.OpenVpn ?: error("Not an OpenVPN profile")
            if (profile.network.transport != null) {
                check(TransportEndpoints.isLocalOpenVpnRelay(settings.ovpnConfig)) {
                    "OpenVPN requires a single local WebSocket relay"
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
            _state.value = EngineState.Failed(e.message ?: "OpenVPN could not start")
            Result.failure(e)
        }
    }

    override suspend fun stop() {
        val old = synchronized(this) { run.also { run = null } } ?: return
        withContext(NonCancellable + Dispatchers.IO) { old.close() }
        _state.value = EngineState.Idle
    }

    override suspend fun statistics(): EngineStats? = synchronized(this) { run }?.stats()

    override suspend fun algorithms(): List<String> = synchronized(this) { run }?.algorithms().orEmpty()

    private suspend fun prepare(profile: Profile, settings: ProtocolSettings.OpenVpn, tun: TunFdProvider): Run {
        val username = settings.usernameRef?.let { secret(it, "username") }
        val password = settings.passwordRef?.let { secret(it, "password") }
        val credential = settings.clientCert?.let { certs.load(it) }
        val keyMaterial = settings.keyMaterialRef?.let { secret(it, "key material") }
        val keyPassword = settings.keyPasswordRef?.let { secret(it, "key passphrase") }
        val credentials = username?.let { Credentials(it, password.orEmpty()) }
        return Run(profile.name, settings.ovpnConfig, keyMaterial, credentials, keyPassword, credential, tun, profile.network.transport != null)
    }

    private suspend fun secret(ref: SecretRef, what: String): String =
        secrets.get(ref) ?: error("The $what is missing from secure storage")

    private fun report(from: Run, state: EngineState) {
        if (synchronized(this) { run === from }) _state.value = state
    }

    /** One OpenVPN process and its management connection. */
    private inner class Run(
        private val name: String,
        private val ovpnConfig: String,
        private val keyMaterial: String?,
        credentials: Credentials?,
        keyPassword: String?,
        private val credential: ClientCredential?,
        private val tun: TunFdProvider,
        private val relayed: Boolean,
    ) : ManagementHost {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val connected = CompletableDeferred<TunConfig>()
        private val session = ManagementSession(name, credentials, keyPassword, credential?.chain?.first()?.pem(), this)
        private val received = ArrayDeque<FileDescriptor>() // guarded by itself
        @Volatile private var dataCipher: String? = null

        fun algorithms(): List<String> = if (up) listOfNotNull(dataCipher) else emptyList()

        private val output = ArrayDeque<String>() // last lines OpenVPN printed, guarded by itself
        private val socketFile = File(context.noBackupFilesDir, "openvpn-management")
        private var listener: LocalSocket? = null
        private var server: LocalServerSocket? = null
        @Volatile private var socket: LocalSocket? = null
        @Volatile private var process: Process? = null
        @Volatile private var closing = false
        @Volatile private var up = false
        @Volatile private var aliveAt: Instant? = null
        @Volatile private var bytes = 0L to 0L

        fun stats(): EngineStats? {
            if (!connected.isCompleted) return null
            // OpenVPN detects a dead server itself (ping-restart) and reconnects: alive while CONNECTED.
            val alive = if (up) Instant.now() else aliveAt
            return EngineStats(bytes.first, bytes.second, alive)
        }

        suspend fun connect(): TunConfig {
            val exe = File(context.applicationInfo.nativeLibraryDir, EXECUTABLE)
            if (!exe.exists()) throw IOException("This build has no OpenVPN engine ($EXECUTABLE is missing)")
            withContext(Dispatchers.IO) {
                socketFile.delete()
                val local = LocalSocket().also { listener = it }
                local.bind(LocalSocketAddress(socketFile.path, LocalSocketAddress.Namespace.FILESYSTEM))
                server = LocalServerSocket(local.fileDescriptor)
                // The configuration goes in on stdin, so the key material never touches the disk.
                val started = ProcessBuilder(exe.path, "--config", "stdin")
                    .directory(context.cacheDir)
                    .redirectErrorStream(true)
                    .apply {
                        environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
                        environment()["TMPDIR"] = context.cacheDir.path
                    }
                    .start()
                process = started
                started.outputStream.use { it.write(fullConfig().toByteArray()) }
                val drained = scope.launch { drain(started) }
                scope.launch {
                    val code = runInterruptible { started.waitFor() }
                    drained.join() // its last lines say why it exited
                    finish(lastOutput() ?: "OpenVPN exited (code $code)")
                }
                scope.launch { accept() }
            }
            return connected.await()
        }

        private fun fullConfig() = buildString {
            append(ovpnConfig.trimEnd()).append('\n')
            keyMaterial?.let { append(it.trimEnd()).append('\n') }
            if (credential != null) {
                val extra = credential.chain.drop(1)
                if (extra.isNotEmpty()) append("<extra-certs>\n").append(extra.joinToString("\n") { it.pem() }).append("\n</extra-certs>\n")
                append("management-external-key nopadding pkcs1 pss digest\n") // see SignAlgorithm
                append("management-external-cert pathfinder\n")
            }
            append("management ").append(socketFile.path).append(" unix\n")
            append("management-client\nmanagement-query-passwords\nmanagement-hold\n")
            append("machine-readable-output\nifconfig-nowarn\nverb 3\n")
        }

        private fun drain(started: Process) {
            started.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    // OpenVPN's own log (verb 3) masks passwords; it echoes the username command, which is dropped.
                    openVpnDataCipher(line)?.let { dataCipher = it }
                    if ("CMD 'username" !in line) Log.i(LOG_TAG, line)
                    synchronized(output) {
                        output.addLast(line)
                        if (output.size > OUTPUT_LINES) output.removeFirst()
                    }
                }
            }
        }

        /** machine-readable-output lines are "time flags message". */
        private fun lastOutput(): String? = session.lastError
            ?: synchronized(output) {
                output.map { it.replace(MACHINE_PREFIX, "") }
                    .lastOrNull { "error" in it.lowercase() }
                    ?.removePrefix("Options error: ")
                    ?.trimEnd('.')
            }

        private suspend fun accept() {
            val accepted = try {
                runInterruptible { server!!.accept() }
            } catch (_: IOException) {
                return // stopped; a process that died is reported by its exit
            }
            socket = accepted
            val input = accepted.inputStream
            val buffer = ByteArray(4096)
            val line = ByteArrayOutputStream()
            try {
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    accepted.ancillaryFileDescriptors?.let { fds -> synchronized(received) { received.addAll(fds) } }
                    for (i in 0 until n) {
                        val b = buffer[i]
                        if (b == '\n'.code.toByte()) {
                            handle(session.onLine(line.toString(Charsets.UTF_8.name()).trimEnd('\r')))
                            line.reset()
                        } else {
                            line.write(b.toInt())
                        }
                    }
                }
            } catch (_: IOException) {
                // closed
            }
            // OpenVPN closes the connection when it exits: the exit, with its last log lines, is reported then.
        }

        private fun handle(event: ManagementSession.Event?) {
            when (event) {
                null -> Unit
                is ManagementSession.Event.Connected -> {
                    up = true
                    aliveAt = Instant.now()
                    if (!connected.complete(event.config)) report(this, EngineState.Connected(event.config))
                }
                is ManagementSession.Event.Reconnecting -> {
                    // A process-level retry can replace the VPN session beneath a healthy
                    // WebSocket. Let the controller verify the new data path as well.
                    if (relayed && up) {
                        finish("OpenVPN is reconnecting through the WebSocket relay")
                        send("signal SIGTERM")
                        return
                    }
                    if (up) aliveAt = Instant.now()
                    up = false
                    dataCipher = null
                }
                is ManagementSession.Event.Bytes -> bytes = event.rx to event.tx
                is ManagementSession.Event.Failed -> {
                    finish(event.reason)
                    send("signal SIGTERM")
                }
            }
        }

        /** The first reason wins: before CONNECTED it fails start(), afterwards the engine state. */
        private fun finish(reason: String) {
            if (closing) return
            if (!connected.completeExceptionally(IOException(reason))) {
                up = false
                report(this, EngineState.Failed(reason))
            }
        }

        override fun send(command: String) {
            val out = socket ?: return
            try {
                synchronized(out) { out.outputStream.write("$command\n".toByteArray()) }
            } catch (_: IOException) {
                // the reader notices the closed connection
            }
        }

        override fun sendWithTun(command: String, config: TunConfig): Boolean {
            val out = socket ?: return false
            val tunFd = try {
                tun.establish(config).dup()
            } catch (_: Exception) { // consent revoked, or the service is gone
                return false
            }
            return try {
                synchronized(out) {
                    out.setFileDescriptorsForSend(arrayOf(tunFd.fileDescriptor))
                    out.outputStream.write("$command\n".toByteArray())
                    out.setFileDescriptorsForSend(null)
                }
                true
            } catch (_: IOException) {
                false
            } finally {
                tunFd.close() // OpenVPN received its own copy
            }
        }

        override fun protectReceived(): Boolean {
            val fd = synchronized(received) { received.removeFirstOrNull() } ?: return false
            return try {
                ParcelFileDescriptor.dup(fd).use { tun.protect(it.fd) }
            } catch (_: IOException) {
                false
            } finally {
                closeQuietly(fd)
            }
        }

        override fun sign(data: ByteArray, algorithm: String): ByteArray {
            val key = (credential ?: error("no client certificate")).privateKey
            val request = SignAlgorithm.parse(algorithm)
            if (request.isMessage) { // TLS: hash and sign in one standard operation
                val name = request.messageSignature().getOrThrow()
                return Signature.getInstance(name).run { initSign(key); update(data); sign() }
            }
            return when (request.padding) {
                // data is the DigestInfo (or the TLS 1.0/1.1 MD5+SHA1 hash): raw PKCS#1 v1.5.
                "RSA_PKCS1_PADDING" -> Signature.getInstance("NONEwithRSA").run { initSign(key); update(data); sign() }
                // OpenVPN padded it already: the raw RSA private-key operation.
                "RSA_NO_PADDING" -> Cipher.getInstance("RSA/ECB/NoPadding").run { init(Cipher.DECRYPT_MODE, key); doFinal(data) }
                "ECDSA" -> Signature.getInstance("NONEwithECDSA").run { initSign(key); update(data); sign() }
                else -> error("${request.padding} signatures are not supported")
            }
        }

        fun close() {
            closing = true
            send("signal SIGTERM")
            process?.let { p ->
                if (!p.waitFor(STOP_WAIT_SECONDS, TimeUnit.SECONDS)) p.destroy()
            }
            listener?.let { local ->
                try {
                    Os.shutdown(local.fileDescriptor, OsConstants.SHUT_RDWR) // unblocks accept()
                } catch (_: ErrnoException) {
                }
            }
            runCatching { socket?.close() }
            runCatching { server?.close() }
            runCatching { listener?.close() }
            socketFile.delete()
            synchronized(received) { received.forEach(::closeQuietly); received.clear() }
            scope.cancel()
            connected.completeExceptionally(IOException("Stopped"))
        }
    }

    private companion object {
        const val EXECUTABLE = "libovpnexec.so"
        const val LOG_TAG = "OpenVPN"
        val MACHINE_PREFIX = Regex("^\\d+\\.\\d+ [0-9a-f]+ ")
        const val OUTPUT_LINES = 40
        const val STOP_WAIT_SECONDS = 3L
    }
}

private fun closeQuietly(fd: FileDescriptor) {
    try {
        Os.close(fd)
    } catch (_: ErrnoException) {
    }
}

private fun X509Certificate.pem(): String =
    "-----BEGIN CERTIFICATE-----\n" +
        Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(encoded) +
        "\n-----END CERTIFICATE-----"

@Module
@InstallIn(SingletonComponent::class)
internal abstract class OpenVpnModule {
    @Binds
    @IntoMap
    @ProtocolKey(Protocol.OPENVPN)
    abstract fun engine(impl: OpenVpnEngine): TunnelEngine
}
