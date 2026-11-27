package com.pathfinder.vpn.tunnel.netbird

import com.pathfinder.vpn.tunnel.api.TunConfig

/** NetBird's tun settings (TunAdapter.ConfigureInterface, GetTunSettings) as a [TunConfig]. Pure. */
internal object NetbirdTun {
    /** NetBird's default: WireGuard over relays and ICE needs headroom below 1500. */
    const val DEFAULT_MTU = 1280

    /** NetBird's tun: [address]/[addressV6] host prefixes, [dns] its resolver (empty: off), ';'-separated search domains and routes. */
    fun config(
        sessionName: String,
        address: String,
        addressV6: String,
        mtu: Int,
        dns: String,
        searchDomains: String,
        routes: String,
    ): TunConfig = TunConfig(
        sessionName = sessionName,
        addresses = listOf(address, addressV6).filter { it.isNotBlank() },
        routes = list(routes),
        dnsServers = listOfNotNull(dns.trim().ifEmpty { null }),
        searchDomains = list(searchDomains),
        mtu = mtu.takeIf { it in 576..9000 } ?: DEFAULT_MTU,
        // Peers and routes cover only the overlay and the networks the admin routes: the rest of
        // the traffic stays outside, as with NetBird's own app.
        allowUnroutedFamilies = true,
        requiresTun = true,
    )

    /** The same tun with the routes and search domains NetBird now wants. */
    fun rerouted(config: TunConfig, routes: String, searchDomains: String) =
        config.copy(routes = list(routes), searchDomains = list(searchDomains))

    /** A new IPv4 ([v6] false) or IPv6 address; empty removes it. */
    fun readdressed(config: TunConfig, address: String, v6: Boolean): TunConfig {
        val others = config.addresses.filter { (':' in it) != v6 }
        return config.copy(addresses = others + listOfNotNull(address.trim().ifEmpty { null }))
    }

    /** One line of IFaceDiscover.IFaces() ("name index mtu flags | addr/prefix ..."); NetBird asks because Android hides netlink. */
    fun interfaceLine(
        name: String,
        index: Int,
        mtu: Int,
        up: Boolean,
        broadcast: Boolean,
        loopback: Boolean,
        pointToPoint: Boolean,
        multicast: Boolean,
        addresses: List<String>,
    ) = "$name $index $mtu $up $broadcast $loopback $pointToPoint $multicast | ${addresses.joinToString(" ")}"

    private fun list(text: String) = text.split(';', ',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
}
