package com.example.pathfinder_vpn.tunnel.transport

import android.content.Context
import android.security.KeyChain
import android.util.Log
import com.example.pathfinder_vpn.core.certs.KnownAliases
import com.example.pathfinder_vpn.tunnel.golib.wsbridge.ClientCerts
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import javax.security.auth.x500.X500Principal

/**
 * The relay's client certificate, asked for by the Go TLS handshake when the server (often a
 * reverse proxy doing mutual TLS) requests one. Tried in order: the relay's [preferred] alias,
 * then every alias this app has been granted ([KnownAliases]); the first whose chain the server
 * accepts wins. Keys stay in KeyChain: Go hands over the whole message and Java signs it.
 * Called on Go threads, never the main thread (KeyChain blocks).
 */
internal class RelayClientCerts(
    private val context: Context,
    private val preferred: String?,
    private val known: KnownAliases,
) : ClientCerts {
    private class Loaded(val key: PrivateKey, val chain: List<X509Certificate>)

    // One relay opens a WebSocket per flow and on every reconnect: read KeyChain once.
    private val loaded = ConcurrentHashMap<String, Loaded>()

    override fun choose(issuers: String): String {
        val accepted = issuers.split(',').filter { it.isNotEmpty() }.mapNotNull { principal(it) }.toSet()
        val candidates = (listOfNotNull(preferred) + known.all()).distinct()
        for (alias in candidates) {
            val credential = load(alias) ?: continue
            if (accepted.isEmpty() || credential.chain.any { it.issuerX500Principal in accepted || it.subjectX500Principal in accepted }) {
                Log.i(TAG, "client certificate: $alias")
                return alias
            }
        }
        Log.w(TAG, "the server asks for a client certificate; none of ${candidates.size} known fits")
        return ""
    }

    override fun chain(alias: String): ByteArray =
        load(alias)?.chain?.fold(ByteArray(0)) { all, cert -> all + cert.encoded } ?: ByteArray(0)

    override fun sign(alias: String, algorithm: String, message: ByteArray): ByteArray {
        val key = load(alias)?.key ?: error("the certificate is no longer available")
        return Signature.getInstance(algorithm).run {
            initSign(key)
            update(message)
            sign()
        }
    }

    private fun load(alias: String): Loaded? = loaded[alias] ?: try {
        val key = KeyChain.getPrivateKey(context, alias)
        val chain = KeyChain.getCertificateChain(context, alias)
        if (key == null || chain.isNullOrEmpty()) null else Loaded(key, chain.toList()).also { loaded[alias] = it }
    } catch (e: Exception) {
        // Removed from the device, or no longer granted to this app.
        Log.w(TAG, "client certificate $alias unavailable: ${e.message}")
        if (alias != preferred) known.forget(alias)
        null
    }

    private fun principal(hex: String): X500Principal? = runCatching {
        X500Principal(ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() })
    }.getOrNull()

    private companion object {
        const val TAG = "WebSocket"
    }
}
