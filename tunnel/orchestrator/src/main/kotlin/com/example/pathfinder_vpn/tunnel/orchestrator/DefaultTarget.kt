package com.example.pathfinder_vpn.tunnel.orchestrator

import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.NetworkOptions
import com.example.pathfinder_vpn.core.model.SplitTunnel.AppMode
import com.example.pathfinder_vpn.tunnel.api.RouteCalculator
import com.example.pathfinder_vpn.tunnel.api.TunConfig
import com.example.pathfinder_vpn.tunnel.api.TunFdProvider
import kotlinx.coroutines.flow.Flow

/**
 * What to connect to when nobody said: always-on started the service, or the QS tile was tapped.
 * Bound by config/managed, which knows the managed policy.
 */
interface DefaultTargetSource {
    suspend fun defaultTarget(): ConnectTarget?

    /** Emits when [defaultTarget] may have changed: profiles, groups, settings or the policy. */
    val changes: Flow<Unit>
}

/**
 * Design section 7.2, in order: what the engine negotiated, then the profile (DNS, MTU, split
 * tunnel), then the managed policy, which wins.
 */
internal fun TunConfig.merge(network: NetworkOptions, policy: TunnelPolicy = TunnelPolicy()): TunConfig {
    val split = network.splitTunnel
    val appMode = policy.splitAppMode ?: split.appMode
    val packages = if (policy.splitAppMode != null) policy.splitPackages else split.packages
    val lan = if (policy.allowLan || split.allowLan) RouteCalculator.LAN else emptyList()
    return copy(
        dnsServers = network.dnsServers.ifEmpty { dnsServers },
        searchDomains = network.searchDomains.ifEmpty { searchDomains },
        mtu = network.mtu ?: mtu,
        routes = split.includedRoutes.ifEmpty { routes },
        // With chosen routes only, the other address family must bypass instead of being blocked.
        allowUnroutedFamilies = allowUnroutedFamilies || split.includedRoutes.isNotEmpty(),
        excludedRoutes = (excludedRoutes + split.excludedRoutes + policy.excludedRoutes + lan).distinct(),
        allowedApps = if (appMode == AppMode.INCLUDE_ONLY) packages else emptyList(),
        disallowedApps = if (appMode == AppMode.EXCLUDE) packages else emptyList(),
    )
}

/**
 * The kill switch's tun: everything the profile would tunnel goes nowhere. Same apps as the real
 * tun, this one included: Android then swaps one for the other in place instead of rebuilding the
 * VPN. Engines reach their servers through protected sockets, and the service answers their DNS.
 */
internal fun blockingConfig(network: NetworkOptions, policy: TunnelPolicy) = TunConfig(
    sessionName = "Reconnecting (traffic blocked)",
    addresses = listOf("10.255.255.254/32", "fd00:ffff:ffff:ffff::1/128"),
    routes = listOf("0.0.0.0/0", "::/0"),
    sinkDns = true,
).merge(network.copy(dnsServers = emptyList(), searchDomains = emptyList(), mtu = null), policy)

internal class ProfileTun(
    private val delegate: TunFdProvider,
    private val network: NetworkOptions,
    private val policy: TunnelPolicy,
) : TunFdProvider {
    override fun establish(config: TunConfig) = delegate.establish(config.merge(network, policy))
    override fun protect(socketFd: Int) = delegate.protect(socketFd)
    override fun resolve(host: String) = delegate.resolve(host)
}
