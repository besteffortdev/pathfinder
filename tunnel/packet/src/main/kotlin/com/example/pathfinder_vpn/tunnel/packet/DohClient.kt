package com.example.pathfinder_vpn.tunnel.packet

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * DNS over HTTPS (RFC 8484), POST with application/dns-message. Our own connection goes through
 * the tunnel like any app's; the server's own name is resolved by the tun's DNS (see [PacketFilter]).
 */
class DohClient(private val url: String) {
    /** The answer to the query at [offset], with the query's id, or null when the server failed. */
    fun query(b: ByteArray, offset: Int, length: Int): ByteArray? {
        val body = b.copyOfRange(offset, offset + length)
        val id0 = body[0]; val id1 = body[1]
        body[0] = 0; body[1] = 0 // RFC 8484 4.1: id 0 makes answers cacheable
        val connection = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (e: IOException) {
            return null.also { Log.w(TAG, "DoH: ${e.message}") }
        }
        return try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", MIME)
            connection.setRequestProperty("Accept", MIME)
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            if (connection.responseCode != 200) return null.also { Log.w(TAG, "DoH: HTTP ${connection.responseCode}") }
            val answer = connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val chunk = ByteArray(4096)
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    out.write(chunk, 0, n)
                    if (out.size() > MAX_ANSWER) return null
                }
                out.toByteArray()
            }
            if (answer.size < 12) return null
            answer[0] = id0; answer[1] = id1
            answer
        } catch (e: IOException) {
            Log.w(TAG, "DoH: ${e.javaClass.simpleName}: ${e.message}")
            connection.disconnect()
            null
        }
        // No disconnect() on success: the connection goes back to the keep-alive pool, saving a TLS handshake per query.
    }

    private companion object {
        const val TAG = "PacketPipeline"
        const val MIME = "application/dns-message"
        const val TIMEOUT_MS = 5_000
        const val MAX_ANSWER = 65_535
    }
}
