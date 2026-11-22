package com.example.pathfinder_vpn.core.model

/**
 * Where a profile's first hop is, for timing it from outside the tunnel ("fastest server first"
 * groups): [tcp] when the server speaks TCP on that port (a TCP connect is then the measure),
 * otherwise UDP (an ICMP echo to the host, and a TCP connect to the port, which a host that
 * doesn't drop it refuses at once).
 */
data class TimedEndpoint(val host: String, val port: Int, val tcp: Boolean)

/** Null for the mesh VPNs, which have no single server, and when the profile names none. */
fun Profile.timedEndpoint(): TimedEndpoint? {
    // Through a relay, the relay is what the phone reaches.
    (network.transport as? Transport.WebSocket)?.let { relay ->
        val url = relay.url.trim()
        val secure = url.startsWith("wss://", ignoreCase = true)
        val authority = url.substringAfter("://").substringBefore('/').substringAfterLast('@')
        return endpoint(authority, if (secure) 443 else 80, tcp = true)
    }
    return when (val s = settings) {
        is ProtocolSettings.WireGuard -> s.peers.map { it.endpoint.trim() }.firstOrNull { it.isNotEmpty() }?.let { endpoint(it, 51820, tcp = false) }
        is ProtocolSettings.OpenVpn -> TransportEndpoints.openVpnRemote(s.ovpnConfig)?.let { TimedEndpoint(it.host, it.port, it.tcp) }
        is ProtocolSettings.Ikev2 -> s.server.takeIf { it.isNotBlank() }?.let { TimedEndpoint(it.trim().removeSurrounding("[", "]"), s.port, tcp = false) }
        is ProtocolSettings.SslVpn -> endpoint(s.server.trim().substringAfter("://").substringBefore('/'), 443, tcp = true)
        else -> null
    }
}

/** "host", "host:port", "[v6]:port" or a bare IPv6 address. */
private fun endpoint(text: String, defaultPort: Int, tcp: Boolean): TimedEndpoint? {
    if (text.isBlank()) return null
    TransportEndpoints.hostPort(text)?.let { (host, port) -> return TimedEndpoint(host, port, tcp) }
    val host = text.removeSurrounding("[", "]")
    if (host.isBlank() || (host.count { it == ':' } == 1)) return null // "host:bad-port"
    return TimedEndpoint(host, defaultPort, tcp)
}
