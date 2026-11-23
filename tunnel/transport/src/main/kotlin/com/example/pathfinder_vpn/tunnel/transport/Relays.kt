package com.example.pathfinder_vpn.tunnel.transport

import android.content.Context
import android.net.ConnectivityManager
import android.os.Process
import android.system.OsConstants
import android.util.Log
import com.example.pathfinder_vpn.core.certs.KnownAliases
import com.example.pathfinder_vpn.core.model.Transport
import com.example.pathfinder_vpn.core.model.TransportEndpoints
import com.example.pathfinder_vpn.core.model.splitCredentials
import com.example.pathfinder_vpn.tunnel.api.Relay
import com.example.pathfinder_vpn.tunnel.api.RelayFactory
import com.example.pathfinder_vpn.tunnel.api.RelayStats
import com.example.pathfinder_vpn.tunnel.golib.GoLibrary
import com.example.pathfinder_vpn.tunnel.golib.wsbridge.Bridge
import com.example.pathfinder_vpn.tunnel.golib.wsbridge.ClientCerts
import com.example.pathfinder_vpn.tunnel.golib.wsbridge.Logger
import com.example.pathfinder_vpn.tunnel.golib.wsbridge.Owners
import com.example.pathfinder_vpn.tunnel.golib.wsbridge.Protector
import com.example.pathfinder_vpn.tunnel.golib.wsbridge.Wsbridge
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** wsbridge in libgojni.so (tunnel/golib/src/main/go/wsbridge). Logs to logcat tag `WebSocket`. */
class GoRelayFactory @Inject constructor(
    @ApplicationContext private val context: Context,
    private val knownAliases: KnownAliases,
) : RelayFactory {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    /**
     * Who sends to the relay's loopback port. Android answers only the app running the active VPN,
     * so before the tun is up (no kill switch) this is -1 and the relay lets only a first sender in.
     */
    private val owners = Owners { tcp, port, relayPort ->
        try {
            connectivity.getConnectionOwnerUid(
                if (tcp) OsConstants.IPPROTO_TCP else OsConstants.IPPROTO_UDP,
                InetSocketAddress(LOOPBACK, port),
                InetSocketAddress(LOOPBACK, relayPort),
            )
        } catch (e: SecurityException) {
            -1
        } catch (e: IllegalArgumentException) {
            -1
        }
    }

    override suspend fun webSocket(
        transport: Transport.WebSocket,
        target: String,
        mode: TransportEndpoints.Mode,
        credentials: String?,
        protect: (Int) -> Boolean,
        resolve: (String) -> List<InetAddress>,
    ): Relay {
        val config = withContext(Dispatchers.IO) { config(transport, target, mode, credentials, resolve) }
        GoLibrary.load()
        GoLibrary.bind(context)
        val certs = RelayClientCerts(context, transport.clientCertAlias, knownAliases)
        val bridge = startCancellable(config, protect, resolve, owners, certs)
        return GoRelay(bridge, mode, serverOf(transport.url), target)
    }

    private class GoRelay(
        private val bridge: Bridge,
        override val mode: TransportEndpoints.Mode,
        override val server: String,
        override val target: String,
    ) : Relay {
        override val localPort = bridge.localPort()

        override fun stats(): RelayStats {
            val values = Json.parseToJsonElement(bridge.stats()).jsonObject
            fun value(key: String) = values[key]?.jsonPrimitive?.long ?: 0
            return RelayStats(value("tx"), value("rx"), value("connects"), value("failures"), value("refused"))
        }

        override fun lastError(): String = bridge.lastError()
        override fun close() = bridge.close()
    }

    /**
     * The server's address is looked up here on the network under the VPN ([resolve]: the VPN's own DNS
     * may answer with an inside address), and again by the bridge before each dial, so Go's resolver
     * is never used.
     */
    private fun config(transport: Transport.WebSocket, target: String, mode: TransportEndpoints.Mode, credentials: String?, resolve: (String) -> List<InetAddress>): String {
        val uri = URI(transport.url.trim())
        val host = uri.host ?: error("The WebSocket URL has no server name")
        val port = uri.port.takeIf { it > 0 } ?: if (uri.scheme.equals("wss", ignoreCase = true)) 443 else 80
        val address = resolve(host).sortedBy { it is Inet6Address }.firstOrNull() ?: throw java.net.UnknownHostException("No address for $host")
        val connect = if (address is Inet6Address) "[${address.hostAddress}]:$port" else "${address.hostAddress}:$port"
        return buildJsonObject {
            put("url", transport.url.trim())
            put("connect", connect)
            transport.sni?.takeIf { it.isNotBlank() }?.let { put("sni", it) }
            put("target", target)
            put("mode", mode.name.lowercase())
            if (transport.headers.isNotEmpty()) putJsonObject("headers") { transport.headers.forEach { (k, v) -> put(k, v) } }
            transport.serverCertPin?.let { put("pin", it) }
            transport.pingSec?.let { put("pingSec", it) }
            // A chosen certificate goes from the first connection; otherwise one is offered only
            // after the server refuses without (client certificate optional at the proxy).
            if (transport.clientCertAlias != null) put("clientCertFirst", true)
            if (!transport.maskFrames) put("zeroMask", true)
            credentials?.let { splitCredentials(it) }?.let { (user, password) ->
                put("username", user)
                put("password", password)
            }
            put("caPem", TrustBundle.pem())
            // Only this app's sockets may use the loopback listener (see owners).
            put("uid", Process.myUid())
        }.toString()
    }

    /** Wsbridge.start blocks for the server check; a cancelled caller closes the bridge when it comes. */
    private suspend fun startCancellable(config: String, protect: (Int) -> Boolean, resolve: (String) -> List<InetAddress>, owners: Owners, certs: ClientCerts): Bridge =
        suspendCancellableCoroutine { continuation ->
            Thread({
                val result = runCatching { Wsbridge.start(config, protector(protect, resolve), owners, certs, LOGGER) }
                result.onSuccess { bridge ->
                    continuation.resume(bridge) { _, value, _ -> value.close() }
                }.onFailure { continuation.resumeWith(Result.failure(it)) }
            }, "wsbridge-start").start()
        }

    private companion object {
        const val TAG = "WebSocket"

        /** IPv4 first, like the first lookup; "" lets the bridge keep its last address. */
        fun protector(protect: (Int) -> Boolean, resolve: (String) -> List<InetAddress>) = object : Protector {
            // The bridge asks again every 0.5 s after a failure: log each new reason once.
            @Volatile private var lastFailure: String? = null

            override fun protect(fd: Int): Boolean = protect(fd)
            override fun resolve(host: String): String = try {
                resolve(host).sortedBy { it is Inet6Address }.firstOrNull()?.hostAddress.orEmpty().also { lastFailure = null }
            } catch (e: java.io.IOException) {
                val why = "Lookup of $host outside the VPN failed: ${e.message}"
                if (why != lastFailure) Log.w(TAG, why)
                lastFailure = why
                ""
            }
        }
        val LOOPBACK: InetAddress = Inet4Address.getByAddress(byteArrayOf(127, 0, 0, 1))
        val LOGGER = Logger { priority, message -> Log.println(priority, TAG, message) }

        fun serverOf(url: String): String {
            val text = url.trim()
            return text.substringBefore("://") + "://" + text.substringAfter("://").substringBefore('/')
        }
    }
}
