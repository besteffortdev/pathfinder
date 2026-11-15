package com.example.pathfinder_vpn.widget

import com.example.pathfinder_vpn.core.designsystem.appString
import com.example.pathfinder_vpn.core.model.AppSettings
import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.FailoverGroup
import com.example.pathfinder_vpn.core.model.ManagedPolicy
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.TunnelState
import com.example.pathfinder_vpn.core.model.effectiveDefaultTarget
import com.example.pathfinder_vpn.core.model.groupId
import com.example.pathfinder_vpn.core.model.isActive
import com.example.pathfinder_vpn.core.model.label

enum class WidgetStatus { OFF, CONNECTING, CONNECTED, FAILING_OVER, BLOCKED, ERROR }

/** A profile or failover group the large widget can switch to; [key] is a ConnectTarget key. */
data class WidgetItem(val key: String, val name: String, val kind: String)

/** Everything the three widgets show, already decided by policy (design section 10.3). */
data class WidgetState(
    val status: WidgetStatus = WidgetStatus.OFF,
    val label: String = appString(R.string.wgt_off),
    /** The running profile or group; the selected one while off. */
    val name: String? = null,
    val error: String? = null,
    val active: Boolean = false,
    /** Highlighted in the list: the running target, else the selected one. */
    val currentKey: String? = null,
    /** Empty when the managed policy does not allow switching. */
    val items: List<WidgetItem> = emptyList(),
    val canSwitch: Boolean = true,
    val canDisconnect: Boolean = true,
)

internal fun widgetState(
    tunnel: TunnelState,
    profiles: List<Profile>,
    groups: List<FailoverGroup>,
    settings: AppSettings,
    policy: ManagedPolicy,
): WidgetState {
    fun profileName(id: String) = profiles.firstOrNull { it.id == id }?.name ?: id
    fun groupName(id: String) = groups.firstOrNull { it.id == id }?.name ?: id
    fun name(target: ConnectTarget) = when (target) {
        is ConnectTarget.Single -> profileName(target.profileId)
        is ConnectTarget.Group -> groupName(target.groupId)
    }

    val selected = effectiveDefaultTarget(profiles, groups, settings.defaultTarget, policy)
    val running: ConnectTarget? = tunnel.groupId?.let(ConnectTarget::Group) ?: when (tunnel) {
        is TunnelState.Connecting -> ConnectTarget.Single(tunnel.profileId)
        is TunnelState.Connected -> ConnectTarget.Single(tunnel.profileId)
        is TunnelState.FailingOver -> ConnectTarget.Single(tunnel.toProfileId)
        else -> null
    }
    val (status, label) = when (tunnel) {
        TunnelState.Disconnected -> WidgetStatus.OFF to appString(R.string.wgt_off)
        is TunnelState.Connecting -> WidgetStatus.CONNECTING to appString(R.string.wgt_connecting)
        is TunnelState.Connected -> WidgetStatus.CONNECTED to appString(R.string.wgt_connected)
        is TunnelState.FailingOver -> WidgetStatus.FAILING_OVER to appString(R.string.wgt_failing_over)
        is TunnelState.Blocking -> WidgetStatus.BLOCKED to appString(R.string.wgt_blocked)
        is TunnelState.Error -> WidgetStatus.ERROR to appString(R.string.wgt_error)
    }

    val usable = profiles.filter { it.enabled && policy.allows(it.protocol) }
    val usableIds = usable.mapTo(HashSet()) { it.id }
    val items = if (!policy.allowProfileSwitch) emptyList() else {
        groups.filter { group -> group.profileIds.any(usableIds::contains) }
            .map { WidgetItem(ConnectTarget.Group(it.id).key, it.name, appString(R.string.wgt_failover_group)) } +
            usable.map { WidgetItem(ConnectTarget.Single(it.id).key, it.name, it.protocol.label()) }
    }
    val current = running ?: selected
    return WidgetState(
        status = status,
        label = label,
        name = current?.let(::name),
        error = (tunnel as? TunnelState.Error)?.reason,
        active = tunnel.isActive,
        currentKey = current?.key,
        items = items,
        canSwitch = policy.allowProfileSwitch,
        canDisconnect = policy.allowUserDisconnect,
    )
}
