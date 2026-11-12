package com.example.pathfinder_vpn.tunnel.openconnect

import com.example.pathfinder_vpn.core.model.ProtocolSettings.SslVpn.Flavor

internal object SslVpnNames {
    /** OpenConnect's protocol names (openconnect --protocol). */
    fun protocol(flavor: Flavor): String = when (flavor) {
        Flavor.ANYCONNECT -> "anyconnect"
        Flavor.FORTINET -> "fortinet"
        Flavor.GLOBALPROTECT -> "gp"
        Flavor.PULSE -> "pulse"
        Flavor.F5 -> "f5"
        Flavor.ARRAY -> "array"
    }

    /** "vpn.example.com[:port][/path]" or a full URL; OpenConnect wants a URL. */
    fun url(server: String): String {
        val text = server.trim()
        return if ("://" in text) text else "https://$text"
    }
}
