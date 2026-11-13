package com.example.pathfinder_vpn.config.parsers

/**
 * An OpenVPN 2.x client configuration, checked for what can run on Android and split in two:
 * [config] can be stored as is, [keyMaterial] holds the secret inline blocks (private key,
 * tls-auth/tls-crypt keys, PKCS#12) and belongs in the secret store.
 */
data class OvpnConfig(
    val config: String,
    val keyMaterial: String?,
    val remotes: List<Remote>,
    /** `auth-user-pass`: the server wants a username and password. */
    val needsCredentials: Boolean,
    /** From an inline `<auth-user-pass>` block, which is removed from [config]. */
    val username: String? = null,
    val password: String? = null,
    /** Inline `<cert>` + `<key>`, or `<pkcs12>`. Without one, a KeyChain certificate may be needed. */
    val hasClientCert: Boolean,
    /** The inline private key is encrypted and needs a passphrase. */
    val keyEncrypted: Boolean,
    /** A pre-shared static key (`secret`) instead of TLS. */
    val staticKey: Boolean = false,
    val warnings: List<String> = emptyList(),
) {
    data class Remote(val host: String, val port: Int, val proto: String)

    /** Neither a certificate nor a password: the server can only accept a certificate from the device. */
    val needsCertificate: Boolean get() = !hasClientCert && !needsCredentials && !staticKey
}

/**
 * Line-based reading of a `.ovpn` file: directives, comments and `<tag>...</tag>` inline blocks.
 * Directives that would run scripts, write files or fight the app over the tun and the
 * management interface are dropped; ones that cannot work (TAP, file references, server mode)
 * are errors the user can act on.
 */
object OvpnParser {
    /** Inline blocks that are credentials. Everything else (ca, cert, ...) is public. */
    private val SECRET_BLOCKS = setOf("key", "tls-auth", "tls-crypt", "tls-crypt-v2", "secret", "pkcs12", "http-proxy-user-pass")
    private val BLOCKS = SECRET_BLOCKS + setOf("ca", "cert", "extra-certs", "dh", "crl-verify", "peer-fingerprint", "auth-user-pass", "connection")

    /** Options whose first argument is a file, unless it is the `[inline]` keyword. */
    private val FILE_OPTIONS = setOf(
        "ca", "cert", "key", "tls-auth", "tls-crypt", "tls-crypt-v2", "secret", "pkcs12",
        "extra-certs", "dh", "crl-verify", "capath", "askpass",
    )

    /** Owned by the app (management interface, logging) or meaningless on Android: dropped quietly. */
    private val DROPPED = setOf(
        "verb", "mute", "log", "log-append", "status", "status-version", "writepid", "daemon", "cd", "chroot",
        "user", "group", "syslog", "config", "machine-readable-output", "echo",
        "dev-node", "iproute", "register-dns", "block-outside-dns", "ip-win32", "route-method", "tap-sleep",
        "dhcp-renew", "dhcp-release", "win-sys", "service", "show-net-up", "allow-nonadmin", "windows-driver",
    )

    /** Any of these stops another client's certificate from the same CA passing as the server (TLS MITM). */
    private val SERVER_CHECKS = setOf("remote-cert-tls", "verify-x509-name", "peer-fingerprint", "remote-cert-eku", "remote-cert-ku")

    /** Scripts and plugins cannot run on Android: dropped with a warning. */
    private val SCRIPTS = setOf(
        "up", "down", "route-up", "route-pre-down", "ipchange", "tls-verify", "auth-user-pass-verify",
        "learn-address", "client-connect", "client-disconnect", "plugin", "script-security", "up-restart", "down-pre",
    )

    fun parse(text: String): Result<OvpnConfig> = try {
        Result.success(parseOrThrow(text))
    } catch (e: ConfParseException) {
        Result.failure(e)
    }

    private class Reader {
        val kept = StringBuilder()
        val secret = StringBuilder()
        val secretTags = mutableSetOf<String>()
        val publicTags = mutableSetOf<String>()
        val directives = mutableSetOf<String>()
        val remotes = mutableListOf<Triple<String, Int?, String?>>()
        val warnings = linkedSetOf<String>()
        var defaultPort: Int? = null
        var defaultProto: String? = null
        var username: String? = null
        var password: String? = null
        var keyEncrypted = false
    }

    private fun parseOrThrow(text: String): OvpnConfig {
        val r = Reader()
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            i++
            val open = BLOCK_OPEN.matchEntire(line)
            if (open != null) {
                val tag = open.groupValues[1].lowercase()
                if (tag !in BLOCKS) fail("<$tag> is not a supported inline block")
                val body = mutableListOf<String>()
                while (true) {
                    if (i >= lines.size) fail("<$tag> is not closed with </$tag>")
                    val inner = lines[i].trim()
                    i++
                    if (inner.equals("</$tag>", ignoreCase = true)) break
                    body += inner
                }
                block(r, tag, body)
                continue
            }
            directive(r, line, inConnection = false)
        }

        if ("dev" !in r.directives) fail("Not an OpenVPN client configuration: there is no 'dev tun' line")
        if (r.remotes.isEmpty()) fail("There is no 'remote' server in the configuration")
        if ("client" !in r.directives && "pull" !in r.directives && "secret" !in r.secretTags && "secret" !in r.directives) {
            fail("Not an OpenVPN client configuration: add 'client'")
        }
        val needsCredentials = "auth-user-pass" in r.directives || r.username != null
        if (r.username != null && "auth-user-pass" !in r.directives) r.kept.appendLine("auth-user-pass")
        val hasCert = ("cert" in r.publicTags && "key" in r.secretTags) || "pkcs12" in r.secretTags
        val checksServer = SERVER_CHECKS.any { it in r.directives } || "peer-fingerprint" in r.publicTags
        if ("secret" !in r.secretTags && !checksServer) {
            r.warnings += "The server's certificate is only checked against the CA: another client of this VPN could pose as the server. " +
                "Ask for 'remote-cert-tls server' or 'verify-x509-name' in the file"
        }
        val proto = r.defaultProto ?: "udp"
        return OvpnConfig(
            config = r.kept.toString(),
            keyMaterial = r.secret.toString().takeIf { it.isNotEmpty() },
            remotes = r.remotes.map { (host, port, p) -> OvpnConfig.Remote(host, port ?: r.defaultPort ?: 1194, p ?: proto) },
            needsCredentials = needsCredentials,
            username = r.username,
            password = r.password,
            hasClientCert = hasCert,
            keyEncrypted = r.keyEncrypted,
            staticKey = "secret" in r.secretTags,
            warnings = r.warnings.toList(),
        )
    }

    private fun block(r: Reader, tag: String, body: List<String>) {
        when (tag) {
            "auth-user-pass" -> {
                // Credentials in the file: lift them out, they go to the secret store.
                r.username = body.getOrNull(0)?.takeIf { it.isNotEmpty() } ?: fail("<auth-user-pass> has no username")
                r.password = body.getOrNull(1).orEmpty()
            }
            "connection" -> {
                r.kept.appendLine("<connection>")
                body.forEach { directive(r, it, inConnection = true) }
                r.kept.appendLine("</connection>")
            }
            else -> {
                if (tag == "key" && body.any { "ENCRYPTED" in it }) r.keyEncrypted = true
                val out = if (tag in SECRET_BLOCKS) r.secret.also { r.secretTags += tag } else r.kept.also { r.publicTags += tag }
                out.appendLine("<$tag>")
                body.forEach(out::appendLine)
                out.appendLine("</$tag>")
            }
        }
    }

    private fun directive(r: Reader, line: String, inConnection: Boolean) {
        if (line.isEmpty() || line.startsWith('#') || line.startsWith(';')) return
        val args = tokens(line)
        val name = args[0].removePrefix("--").lowercase()
        val out = r.kept
        when {
            name in DROPPED || name.startsWith("management") -> return
            name in SCRIPTS -> r.warnings += "Ignored '$name': scripts cannot run on Android"
            name.startsWith("pkcs11") || name == "cryptoapicert" ->
                fail("'$name' (smart card) is not supported: use a certificate from the Android credential store")
            name == "server" || name == "tls-server" || (name == "mode" && args.getOrNull(1) == "server") ->
                fail("This is an OpenVPN server configuration, not a client one")
            name == "dev" || name == "dev-type" -> {
                val dev = args.getOrNull(1)?.lowercase() ?: fail("'$name' needs a value")
                if (dev.startsWith("tap")) fail("TAP (layer 2) tunnels are not supported on Android: ask for a TUN configuration")
                r.directives += "dev"
                out.appendLine(if (name == "dev") "dev tun" else line)
            }
            name in FILE_OPTIONS && args.size > 1 && args[1] != "[inline]" -> {
                if (name == "askpass") fail("'askpass' points to a file: the app asks for the key passphrase instead")
                fail("'$name ${args[1]}' points to a separate file: paste the file into the .ovpn as <$name>...</$name>")
            }
            name == "auth-user-pass" -> {
                if (args.size > 1) r.warnings += "The username and password file was ignored: enter them in the app instead"
                r.directives += name
                out.appendLine("auth-user-pass")
            }
            name == "remote" -> {
                val host = args.getOrNull(1) ?: fail("'remote' needs a server name")
                val port = args.getOrNull(2)?.let { port(it, "remote $host") }
                val proto = args.getOrNull(3)?.let(::proto)
                r.remotes += Triple(host, port, proto)
                out.appendLine(line)
            }
            name == "port" || name == "rport" -> {
                val port = port(args.getOrNull(1) ?: fail("'$name' needs a number"), name)
                if (!inConnection) r.defaultPort = port
                out.appendLine(line)
            }
            name == "proto" -> {
                val proto = proto(args.getOrNull(1) ?: fail("'proto' needs a value"))
                if (!inConnection) r.defaultProto = proto
                out.appendLine(line)
            }
            else -> {
                // TLS 1.3 offers the hybrid X25519MLKEM768 by default (OpenSSL 4); these turn it off.
                val groups = args.getOrNull(1).orEmpty()
                if (name == "tls-groups" && !groups.contains("MLKEM", ignoreCase = true)) {
                    r.warnings += "'tls-groups $groups' leaves out the post-quantum key exchange: add X25519MLKEM768 first"
                }
                if (name == "tls-version-max" && groups in setOf("1.0", "1.1", "1.2")) {
                    r.warnings += "'tls-version-max $groups' rules out TLS 1.3 and its post-quantum key exchange"
                }
                r.directives += name
                out.appendLine(line)
            }
        }
    }

    private fun port(text: String, what: String): Int =
        text.toIntOrNull()?.takeIf { it in 1..65535 } ?: fail("'$what': '$text' is not a port")

    private fun proto(text: String): String = when (val p = text.lowercase()) {
        "udp", "udp4", "udp6" -> "udp"
        "tcp", "tcp4", "tcp6", "tcp-client", "tcp4-client", "tcp6-client" -> "tcp"
        "tcp-server" -> fail("This is an OpenVPN server configuration, not a client one")
        else -> fail("'$p' is not a protocol OpenVPN knows")
    }

    /** OpenVPN's own quoting: whitespace separates, "double" and 'single' quotes group, \ escapes. */
    internal fun tokens(line: String): List<String> {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var inToken = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c == '\\' && quote != '\'' && i + 1 < line.length -> { current.append(line[++i]); inToken = true }
                quote != null && c == quote -> quote = null
                quote != null -> current.append(c)
                c == '"' || c == '\'' -> { quote = c; inToken = true }
                c.isWhitespace() -> if (inToken) { out += current.toString(); current.clear(); inToken = false }
                else -> { current.append(c); inToken = true }
            }
            i++
        }
        if (quote != null) fail("Unclosed quote in: $line")
        if (inToken) out += current.toString()
        return out
    }

    private val BLOCK_OPEN = Regex("<([A-Za-z0-9-]+)>")

    private fun fail(message: String): Nothing = throw ConfParseException(message)
}
