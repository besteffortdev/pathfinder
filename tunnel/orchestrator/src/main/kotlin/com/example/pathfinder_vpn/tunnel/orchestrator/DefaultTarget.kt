package com.example.pathfinder_vpn.tunnel.orchestrator

import com.example.pathfinder_vpn.core.database.ProfileRepository
import com.example.pathfinder_vpn.core.datastore.SettingsRepository
import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.NetworkOptions
import com.example.pathfinder_vpn.tunnel.api.TunConfig
import com.example.pathfinder_vpn.tunnel.api.TunFdProvider
import javax.inject.Inject
import kotlinx.coroutines.flow.first

/** What to connect to when nobody said: always-on started the service, or the QS tile was tapped. */
internal fun interface DefaultTargetSource {
    suspend fun defaultTarget(): ConnectTarget?
}

/** The profile selected on Home, or the first one when that selection is missing or stale. */
internal class StoredDefaultTarget @Inject constructor(
    private val settings: SettingsRepository,
    private val profiles: ProfileRepository,
) : DefaultTargetSource {
    override suspend fun defaultTarget(): ConnectTarget? {
        val all = profiles.observeAll().first()
        val selected = settings.settings.first().defaultProfileId
        val id = selected?.takeIf { wanted -> all.any { it.id == wanted } } ?: all.firstOrNull()?.id
        return id?.let(ConnectTarget::Single)
    }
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
