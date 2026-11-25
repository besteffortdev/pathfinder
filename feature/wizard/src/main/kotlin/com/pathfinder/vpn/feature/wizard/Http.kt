package com.pathfinder.vpn.feature.wizard

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Small blocking HTTPS client for the providers' APIs; call on an IO thread. */
internal object Http {
    private const val TIMEOUT_MS = 20_000

    /** Proton's full server list is several megabytes. */
    private const val MAX_BYTES = 48 * 1024 * 1024

    /** Status and body; an error status keeps its body (the APIs explain themselves there). */
    fun request(
        url: String,
        method: String = "GET",
        body: String? = null,
        contentType: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): Pair<Int, String> {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.requestMethod = method
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            if (body != null) {
                connection.doOutput = true
                contentType?.let { connection.setRequestProperty("Content-Type", it) }
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            // InputStream.readNBytes needs API 33.
            val text = stream?.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    if (out.size() > MAX_BYTES) throw IOException("answer too large")
                }
                out.toString(Charsets.UTF_8.name())
            }.orEmpty()
            return status to text
        } finally {
            connection.disconnect()
        }
    }
}
