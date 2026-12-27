package com.pathfinder.vpn

import com.pathfinder.vpn.config.managed.ManagedPolicyRepository
import com.pathfinder.vpn.core.datastore.SettingsRepository
import com.pathfinder.vpn.core.model.AppIcon
import com.pathfinder.vpn.core.model.effectiveAppIcon
import com.pathfinder.vpn.tunnel.service.R as ServiceR
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

/** Whether a discreet launcher icon is in use: notifications then show neither the VPN icon nor any names. */
@Singleton
class Discretion @Inject constructor(
    private val settings: SettingsRepository,
    private val policy: ManagedPolicyRepository,
) {
    suspend fun active(): Boolean = effectiveAppIcon(settings.settings.first(), policy.policy.value) != AppIcon.DEFAULT
}

internal fun notificationIcon(discreet: Boolean) = if (discreet) ServiceR.drawable.ic_notification_neutral else ServiceR.drawable.ic_stat_vpn
