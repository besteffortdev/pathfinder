package com.example.pathfinder_vpn.tunnel.tailscale

import com.example.pathfinder_vpn.tunnel.api.TunConfig

/**
 * What Tailscale puts on its VpnService.Builder, collected into a [TunConfig] so the service
 * merges split tunnel, policy and sink DNS as for every engine. Pure, for tests.
 */
internal class TailscaleTun {
    private val addresses = mutableListOf<String>()
    private val routes = mutableListOf<String>()
    private val excluded = mutableListOf<String>()
    private val dns = mutableListOf<String>()
    private val domains = mutableListOf<String>()
    private var mtu: Int? = null

    fun setMtu(value: Int) { mtu = value }
    fun addAddress(address: String, prefix: Int) { addresses += cidr(address, prefix) }
    fun addRoute(address: String, prefix: Int) { routes += cidr(address, prefix) }
    fun excludeRoute(address: String, prefix: Int) { excluded += cidr(address, prefix) }
    fun addDnsServer(address: String) { dns += address.substringBefore('%') }
    fun addSearchDomain(domain: String) { domain.trim().trimEnd('.').takeIf { it.isNotEmpty() }?.let { domains += it } }

    fun config(sessionName: String) = TunConfig(
        sessionName = sessionName,
        addresses = addresses.distinct(),
        routes = routes.distinct(),
        excludedRoutes = excluded.distinct(),
        dnsServers = dns.distinct(),
        searchDomains = domains.distinct(),
        mtu = mtu?.takeIf { it in 576..9000 } ?: DEFAULT_MTU,
        // The tailnet, its subnet routes and an exit node's default route: other traffic stays
        // outside unless an exit node is used, as with Tailscale's own app.
        allowUnroutedFamilies = true,
        // Tailscale reads the tun's name with TUNGETIFF.
        requiresTun = true,
    )

    private fun cidr(address: String, prefix: Int) = "${address.substringBefore('%')}/$prefix"

    companion object {
        const val DEFAULT_MTU = 1280
    }
}
