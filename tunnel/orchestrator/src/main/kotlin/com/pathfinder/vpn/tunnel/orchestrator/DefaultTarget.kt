package com.pathfinder.vpn.tunnel.orchestrator

import com.pathfinder.vpn.core.model.ConnectTarget
import com.pathfinder.vpn.core.model.NetworkOptions
import com.pathfinder.vpn.core.model.SplitTunnel.AppMode
import com.pathfinder.vpn.tunnel.api.RouteCalculator
import com.pathfinder.vpn.tunnel.api.TunConfig
import com.pathfinder.vpn.tunnel.api.TunFdProvider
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

/** Merges the tun settings (design 7.2): the engine's, then the profile's (DNS, MTU, split tunnel), then the managed policy's. */
internal fun TunConfig.merge(network: NetworkOptions, policy: TunnelPolicy = TunnelPolicy()): TunConfig {
    val split = network.splitTunnel
    val appMode = policy.splitAppMode ?: split.appMode
    val packages = if (policy.splitAppMode != null) policy.splitPackages else split.packages
    val dns = network.dnsServers.ifEmpty { dnsServers }
    // The VPN's own DNS often has a private address (Proton 10.2.0.1): it must stay in the tunnel.
    val lan = if (policy.allowLan || split.allowLan) RouteCalculator.without(RouteCalculator.LAN, dns) else emptyList()
    return copy(
        verifyDataPath = network.transport != null && !sinkDns,
        dnsServers = dns,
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

/** The kill switch's tun: blocks what the profile would tunnel, with the same app lists so Android swaps it in place. */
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
