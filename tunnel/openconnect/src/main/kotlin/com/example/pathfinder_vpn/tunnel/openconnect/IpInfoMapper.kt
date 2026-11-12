package com.example.pathfinder_vpn.tunnel.openconnect

import com.example.pathfinder_vpn.tunnel.api.TunConfig
import org.infradead.libopenconnect.LibOpenConnect.IPInfo

/**
 * The tun OpenConnect negotiated, as a [TunConfig]. OpenConnect reports IPv4 as an address plus a
 * dotted netmask, IPv6 as "address/prefix", and split routes as "network/netmask" or
 * "network/prefix". Without split includes everything goes through the tunnel.
 */
internal object IpInfoMapper {
    fun map(name: String, info: IPInfo): TunConfig {
        val addresses = buildList {
            info.addr?.let { add("$it/${prefix(info.netmask, 32) ?: 32}") }
            when {
                info.netmask6?.contains('/') == true -> add(info.netmask6)
                info.addr6 != null -> add("${info.addr6}/128")
            }
        }
        require(addresses.isNotEmpty()) { "The server did not assign an address" }
        val includes = info.splitIncludes.mapNotNull(::cidr)
        val routes = includes.ifEmpty {
            listOfNotNull("0.0.0.0/0".takeIf { info.addr != null }, "::/0".takeIf { addresses.any { ':' in it } })
        }
        return TunConfig(
            sessionName = name,
            addresses = addresses,
            routes = routes,
            dnsServers = info.DNS.filter { it.isNotBlank() },
            searchDomains = info.domain?.split(' ', ',')?.filter { it.isNotBlank() }.orEmpty(),
            mtu = info.MTU.takeIf { it in 576..9000 },
            excludedRoutes = info.splitExcludes.mapNotNull(::cidr).filterNot { it == "0.0.0.0/32" },
        )
    }

    /** "10.0.0.0/255.0.0.0" or "10.0.0.0/8" or "fd00::/8" as CIDR; a bare address as a host route. */
    fun cidr(route: String): String? {
        val text = route.trim()
        val slash = text.indexOf('/')
        val address = if (slash < 0) text else text.substring(0, slash)
        if (address.isEmpty()) return null
        val v6 = ':' in address
        val max = if (v6) 128 else 32
        val length = if (slash < 0) max else prefix(text.substring(slash + 1), max) ?: return null
        return "$address/$length"
    }

    /** A prefix length or a dotted IPv4 netmask (contiguous) as a prefix length. */
    fun prefix(mask: String?, max: Int): Int? {
        val text = mask?.trim() ?: return null
        text.toIntOrNull()?.let { return it.takeIf { n -> n in 0..max } }
        if (max != 32) return null
        val parts = text.split('.').map { it.toIntOrNull() ?: return null }
        if (parts.size != 4 || parts.any { it !in 0..255 }) return null
        val bits = parts.fold(0L) { acc, b -> (acc shl 8) or b.toLong() }
        val length = java.lang.Long.bitCount(bits)
        val expected = if (length == 0) 0L else (0xFFFFFFFFL shl (32 - length)) and 0xFFFFFFFFL
        return length.takeIf { bits == expected }
    }
}
