package com.example.pathfinder_vpn.feature.diagnostics

/**
 * Removes secrets from diagnostics text: every stored secret by value (keys, passwords, user names
 * the profiles hold), then anything shaped like one (PEM blocks, WireGuard-style keys,
 * `password=`/`token:`/cookie values, credentials in URLs). Public keys of that shape go too.
 */
class Redactor(secrets: Collection<String>) {
    // Longest first, so a secret containing another one is replaced whole.
    private val values = secrets.map { it.trim() }.filter { it.length >= MIN_SECRET_LENGTH }.distinct().sortedByDescending { it.length }

    fun redact(text: String): String {
        var out = text
        for (value in values) out = out.replace(value, SECRET)
        out = PEM.replace(out) { "-----BEGIN ${it.groupValues[1]}----- $REMOVED -----END ${it.groupValues[1]}-----" }
        out = URL_CREDENTIALS.replace(out) { "${it.groupValues[1]}$SECRET@" }
        out = ASSIGNMENT.replace(out) { "${it.groupValues[1]}${it.groupValues[2]}$SECRET" }
        out = KEY_32_BYTES.replace(out, SECRET)
        return out
    }

    companion object {
        const val SECRET = "[secret]"
        const val REMOVED = "[removed]"

        /** Shorter values (a PIN-like "1234") would blank out unrelated numbers. */
        private const val MIN_SECRET_LENGTH = 4
        private val PEM = Regex("-----BEGIN ([A-Z0-9 ]+)-----[\\s\\S]*?-----END \\1-----")
        private val URL_CREDENTIALS = Regex("([a-zA-Z][a-zA-Z0-9+.-]*://)[^/\\s:@]+:[^/\\s@]+@")
        private val ASSIGNMENT = Regex(
            "(?i)\\b(password|passwd|passphrase|secret|psk|token|auth-token|cookie|session-?id|webvpn|otp)(\\s*[=:]\\s*)(\"[^\"]*\"|[^\\s;,&]+)",
        )

        /** Base64 of 32 bytes: WireGuard private, public and preshared keys. */
        private val KEY_32_BYTES = Regex("(?<![A-Za-z0-9+/])[A-Za-z0-9+/]{43}=(?![A-Za-z0-9+/=])")
    }
}
