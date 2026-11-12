package com.example.pathfinder_vpn.tunnel.orchestrator

import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.NetworkOptions
import com.example.pathfinder_vpn.tunnel.api.TunConfig
import com.example.pathfinder_vpn.tunnel.api.TunFdProvider

/**
 * What to connect to when nobody said: always-on started the service, or the QS tile was tapped.
 * Bound by config/managed, which knows the managed policy.
 */
fun interface DefaultTargetSource {
    suspend fun defaultTarget(): ConnectTarget?
}

/** The profile's own DNS, search domains and MTU win over what the engine negotiated. */
internal fun TunConfig.merge(network: NetworkOptions): TunConfig = copy(
    dnsServers = network.dnsServers.ifEmpty { dnsServers },
    searchDomains = network.searchDomains.ifEmpty { searchDomains },
    mtu = network.mtu ?: mtu,
)

internal class ProfileTun(private val delegate: TunFdProvider, private val network: NetworkOptions) : TunFdProvider {
    override fun establish(config: TunConfig) = delegate.establish(config.merge(network))
    override fun protect(socketFd: Int) = delegate.protect(socketFd)
}
