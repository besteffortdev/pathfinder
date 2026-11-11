package com.example.pathfinder_vpn.tunnel.wireguard

import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.tunnel.api.EngineStats
import com.example.pathfinder_vpn.tunnel.api.TunConfig
import java.net.Inet6Address
import java.net.InetAddress
import java.time.Instant
import java.util.Base64

/** A peer with its secrets loaded and its endpoint resolved to "ip:port". */
internal data class ResolvedPeer(
    val publicKey: String,
    val presharedKey: String?,
    val endpoint: String,
    val allowedIps: List<String>,
    val persistentKeepalive: Int?,
)

/** The wireguard-go "set" configuration (cross-platform userspace protocol); keys go in as hex. */
internal fun buildUapi(privateKey: String, listenPort: Int?, peers: List<ResolvedPeer>): String = buildString {
    append("private_key=").append(privateKey.keyToHex()).append('\n')
    listenPort?.let { append("listen_port=").append(it).append('\n') }
    append("replace_peers=true\n")
    for (peer in peers) {
        append("public_key=").append(peer.publicKey.keyToHex()).append('\n')
        peer.presharedKey?.let { append("preshared_key=").append(it.keyToHex()).append('\n') }
        append("endpoint=").append(peer.endpoint).append('\n')
        peer.persistentKeepalive?.let { append("persistent_keepalive_interval=").append(it).append('\n') }
        peer.allowedIps.forEach { append("allowed_ip=").append(it).append('\n') }
    }
}

private fun String.keyToHex(): String {
    val bytes = Base64.getDecoder().decode(this)
    require(bytes.size == 32) { "Not a WireGuard key" }
    return bytes.joinToString("") { "%02x".format(it) }
}

/** "host:51820" or "[2001:db8::1]:51820" -> (host, port). */
internal fun splitEndpoint(endpoint: String): Pair<String, Int> {
    val host = if (endpoint.startsWith('[')) endpoint.substringBefore("]:").drop(1) else endpoint.substringBeforeLast(':')
    val port = requireNotNull(endpoint.substringAfterLast(':', "").toIntOrNull()) { "Endpoint '$endpoint' must be host:port" }
    return host to port
}

internal fun formatEndpoint(address: InetAddress, port: Int): String =
    if (address is Inet6Address) "[${address.hostAddress}]:$port" else "${address.hostAddress}:$port"

internal const val DEFAULT_MTU = 1280

/** WireGuard negotiates nothing: the tun is the profile's addresses plus every peer's AllowedIPs. */
internal fun ProtocolSettings.WireGuard.toTunConfig(sessionName: String): TunConfig {
    val routes = peers.flatMap { it.allowedIps }.distinct()
    val fullTunnel = peers.size == 1 && routes.any { it.endsWith("/0") }
    return TunConfig(
        sessionName = sessionName,
        addresses = addresses,
        routes = routes,
        mtu = DEFAULT_MTU,
        // Same rule as the official client: only a single-peer full tunnel blocks the other family.
        allowUnroutedFamilies = !fullTunnel,
    )
}

/** Totals over all peers from a wireguard-go "get" dump. */
internal fun parseStats(dump: String): EngineStats {
    var rx = 0L
    var tx = 0L
    var handshake = 0L
    for (line in dump.lineSequence()) {
        val value = line.substringAfter('=', "").toLongOrNull() ?: continue
        when (line.substringBefore('=')) {
            "rx_bytes" -> rx += value
            "tx_bytes" -> tx += value
            "last_handshake_time_sec" -> handshake = maxOf(handshake, value)
        }
    }
    return EngineStats(rx, tx, Instant.ofEpochSecond(handshake).takeIf { handshake > 0 })
}
