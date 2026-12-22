package com.pathfinder.vpn.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * How a profile reaches its server when it shouldn't go there directly (app/websocket-chaining-plan.md).
 * The engine talks to a relay on 127.0.0.1 and the relay carries its traffic.
 */
@Serializable
sealed interface Transport {
    /** Over a WebSocket to a wstunnel server, which forwards to [target]; the @SerialName values are a persistence contract. */
    @Serializable
    @SerialName("websocket")
    data class WebSocket(
        /** ws:// or wss://host[:port][/prefix]; the path is wstunnel's upgrade path prefix (its secret). */
        val url: String,
        /** host:port the wstunnel server connects to; null: the profile's own server. */
        val target: String? = null,
        val mode: Mode = Mode.AUTO,
        /** TLS server name and Host header, when they differ from the URL host (CDN). */
        val sni: String? = null,
        val headers: Map<String, String> = emptyMap(),
        /** "pin-sha256:<base64>" or "sha256:<hex>" of the server's public key; replaces the chain check. */
        val serverCertPin: String? = null,
        /** WebSocket ping interval; null: 30 s. */
        val pingSec: Int? = null,
        /** HTTP basic auth on the upgrade request (wstunnel --http-upgrade-credentials), as "user:password". */
        val credentialsRef: SecretRef? = null,
        /**
         * KeyChain alias tried first when the server asks for a client certificate. Null: chosen
         * automatically among the certificates this app may use that the server accepts.
         */
        val clientCertAlias: String? = null,
        /**
         * Mask frames with a random key, as RFC 6455 asks. False: an all-zero key, for a wstunnel
         * server started without --websocket-mask-frame (it forwards frames without unmasking).
         */
        val maskFrames: Boolean = true,
    ) : Transport {
        enum class Mode {
            /** UDP for WireGuard and IKEv2, OpenVPN's own protocol. */
            AUTO, UDP, TCP,
        }
    }
}

fun Transport.secretRefs(): List<SecretRef> = when (this) {
    is Transport.WebSocket -> listOfNotNull(credentialsRef)
}

fun Transport.mapSecretRefs(map: (SecretRef) -> SecretRef): Transport = when (this) {
    is Transport.WebSocket -> copy(credentialsRef = credentialsRef?.let(map))
}

/** Basic auth user name and password, from the "user:password" a credentials secret holds. */
fun splitCredentials(value: String): Pair<String, String> = value.substringBefore(':') to value.substringAfter(':', "")

/** The protocols a [Transport] can carry. */
fun Protocol.supportsTransport(): Boolean = this == Protocol.WIREGUARD || this == Protocol.OPENVPN || this == Protocol.IKEV2

/** A setup error in [transport] for a profile with [settings], or null. */
fun transportProblem(transport: Transport, settings: ProtocolSettings): String? = when (transport) {
    is Transport.WebSocket -> {
        val url = transport.url.trim()
        val scheme = url.substringBefore("://", "").lowercase()
        val host = url.substringAfter("://", "").substringBefore('/').substringBefore('?')
        when {
            scheme != "ws" && scheme != "wss" -> "The WebSocket URL must start with ws:// or wss://"
            host.isEmpty() || host.startsWith(':') -> "The WebSocket URL has no server name"
            '?' in url || '#' in url -> "The WebSocket URL can't have a query or fragment"
            transport.serverCertPin != null && !isKeyPin(transport.serverCertPin) ->
                "The WebSocket server pin must be pin-sha256:<base64> or sha256:<hex>"
            transport.pingSec != null && transport.pingSec !in 5..600 -> "The WebSocket ping interval must be 5 to 600 seconds"
            transport.target != null && TransportEndpoints.hostPort(transport.target) == null -> "The WebSocket target must be host:port"
            transport.target == null && TransportEndpoints.target(settings) == null -> TransportEndpoints.noTarget(settings)
            else -> null
        }
    }
}

private fun isKeyPin(pin: String) = (pin.startsWith("pin-sha256:") || pin.startsWith("sha256:")) && ServerCertPin.isValid(pin)

/** Where a relayed engine's server is, and how to point the engine at the relay instead. */
object TransportEndpoints {
    const val LOOPBACK = "127.0.0.1"
    private const val OPENVPN_PORT = 1194

    enum class Mode { UDP, TCP }

    /** host:port the relay should reach for [settings], or null when it can't tell. */
    fun target(settings: ProtocolSettings): String? = when (settings) {
        is ProtocolSettings.WireGuard -> settings.peers.map { it.endpoint }.filter { it.isNotBlank() }.singleOrNull()
        is ProtocolSettings.OpenVpn -> openVpnRemote(settings.ovpnConfig)?.let { join(it.host, it.port) }
        // UDP encapsulation from the first packet (android_service.c, connection.natt), so 4500.
        is ProtocolSettings.Ikev2 -> join(settings.server, if (settings.port == 500) 4500 else settings.port)
        else -> null
    }

    fun noTarget(settings: ProtocolSettings): String = when (settings) {
        is ProtocolSettings.WireGuard -> "Set the WebSocket target: the relay carries one peer endpoint"
        is ProtocolSettings.OpenVpn -> "Set the WebSocket target: the configuration has no remote"
        else -> "This protocol can't go over a WebSocket"
    }

    fun mode(settings: ProtocolSettings, wanted: Transport.WebSocket.Mode): Mode = when (wanted) {
        Transport.WebSocket.Mode.UDP -> Mode.UDP
        Transport.WebSocket.Mode.TCP -> Mode.TCP
        Transport.WebSocket.Mode.AUTO -> when (settings) {
            is ProtocolSettings.OpenVpn -> if (openVpnRemote(settings.ovpnConfig)?.tcp == true) Mode.TCP else Mode.UDP
            else -> Mode.UDP
        }
    }

    /** [settings] pointed at the relay on 127.0.0.1:[port], carried with [mode]. */
    fun throughRelay(settings: ProtocolSettings, port: Int, mode: Mode): ProtocolSettings = when (settings) {
        is ProtocolSettings.WireGuard -> settings.copy(
            peers = settings.peers.map { if (it.endpoint.isBlank()) it else it.copy(endpoint = "$LOOPBACK:$port") },
        )
        is ProtocolSettings.OpenVpn -> settings.copy(ovpnConfig = openVpnThroughRelay(settings.ovpnConfig, port, mode))
        is ProtocolSettings.Ikev2 -> settings.copy(
            server = LOOPBACK,
            port = port,
            // The server's identity stays its name, not the relay's address.
            remoteId = settings.remoteId?.takeIf { it.isNotBlank() } ?: settings.server,
            // The relay's address never changes; the WebSocket handles network changes itself.
            mobike = false,
        )
        else -> settings
    }

    internal data class Remote(val host: String, val port: Int, val tcp: Boolean)

    private val disallowedRelayOptions = setOf("config", "float", "http-proxy", "socks-proxy", "remote-random-hostname")

    /** The native client must only receive the relay's single local endpoint. */
    fun isLocalOpenVpnRelay(config: String): Boolean =
        openVpnRemote(config, relayOnly = true)?.host == LOOPBACK

    /** The first remote of a .ovpn, global or in the first connection block. */
    internal fun openVpnRemote(config: String, relayOnly: Boolean = false): Remote? {
        var globalPort: Int? = null
        var globalProto: String? = null
        var first: Triple<String, Int?, String?>? = null
        var connectionProto: String? = null
        var block: String? = null
        var inFirstConnection = false
        var connections = 0
        for (raw in config.lineSequence()) {
            val line = raw.trim()
            val opening = Regex("^<([A-Za-z0-9-]+)>$").find(line)?.groupValues?.get(1)
            if (block == null && opening != null) {
                block = opening
                if (opening == "connection") {
                    if (relayOnly) return null
                    inFirstConnection = connections++ == 0
                }
                continue
            }
            if (block != null && line == "</$block>") {
                if (block == "connection") inFirstConnection = false
                block = null
                continue
            }
            if (block != null && block != "connection") continue
            val words = words(line) ?: continue
            if (relayOnly && words[0] in disallowedRelayOptions) return null
            if (relayOnly && words[0] == "remote" && first != null) return null
            when (words[0]) {
                "remote" -> if (words.size >= 2 && (block == null || inFirstConnection)) {
                    if (first == null) first = Triple(words[1], words.getOrNull(2)?.toIntOrNull(), words.getOrNull(3))
                }
                "port", "rport" -> if (block == null) globalPort = words.getOrNull(1)?.toIntOrNull() ?: globalPort
                "proto" -> if (block == null) globalProto = words.getOrNull(1) else if (inFirstConnection) connectionProto = words.getOrNull(1)
            }
        }
        val (host, port, proto) = first ?: return null
        val effective = (proto ?: connectionProto ?: globalProto ?: "udp").lowercase()
        return Remote(host, port ?: globalPort ?: OPENVPN_PORT, effective.startsWith("tcp"))
    }

    /** The .ovpn with its remotes, connection blocks and proxies replaced by the relay; inline blocks are kept. */
    internal fun openVpnThroughRelay(config: String, port: Int, mode: Mode): String {
        val dropped = disallowedRelayOptions + setOf(
            "remote", "remote-random", "proto", "port", "rport", "lport", "bind",
            "http-proxy-option", "http-proxy-user-pass", "socks-proxy-retry",
        ) + if (mode == Mode.TCP) setOf("explicit-exit-notify") else emptySet() // UDP only
        val out = StringBuilder()
        var block: String? = null
        for (raw in config.lineSequence()) {
            val line = raw.trim()
            if (block == null) {
                val opening = Regex("^<([A-Za-z0-9-]+)>$").find(line)?.groupValues?.get(1)
                if (opening != null) {
                    block = opening
                    if (opening != "connection") out.append(raw).append('\n')
                    continue
                }
                val word = words(line)?.get(0)
                if (word != null && word in dropped) continue
                out.append(raw).append('\n')
            } else {
                if (block != "connection") out.append(raw).append('\n')
                if (line == "</$block>") block = null
            }
        }
        out.append("# Pathfinder: through the WebSocket relay\n")
        out.append("remote $LOOPBACK $port\n")
        out.append(if (mode == Mode.TCP) "proto tcp-client\n" else "proto udp\n")
        out.append("nobind\n")
        return out.toString()
    }

    /** Splits "host:port" or "[v6]:port". */
    fun hostPort(value: String): Pair<String, Int>? {
        val text = value.trim()
        val (host, port) = if (text.startsWith("[")) {
            val end = text.indexOf("]:").takeIf { it > 0 } ?: return null
            text.substring(1, end) to text.substring(end + 2)
        } else {
            if (text.count { it == ':' } != 1) return null
            text.substringBefore(':') to text.substringAfter(':')
        }
        val number = port.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        return if (host.isBlank()) null else host to number
    }

    private fun join(host: String, port: Int) = if (':' in host) "[$host]:$port" else "$host:$port"

    private fun words(line: String): List<String>? {
        if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) return null
        val parts = line.removePrefix("\uFEFF").trimStart().split(Regex("\\s+"))
        val directive = parts[0].trim('"', '\'').removePrefix("--")
        return if (directive == parts[0]) parts else listOf(directive) + parts.drop(1)
    }
}
