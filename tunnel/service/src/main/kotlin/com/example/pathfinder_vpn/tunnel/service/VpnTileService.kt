package com.example.pathfinder_vpn.tunnel.service

import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.example.pathfinder_vpn.config.managed.ManagedPolicyRepository
import android.graphics.drawable.Icon
import com.example.pathfinder_vpn.core.datastore.SettingsRepository
import com.example.pathfinder_vpn.core.model.AppIcon
import com.example.pathfinder_vpn.core.model.TunnelState
import com.example.pathfinder_vpn.core.model.effectiveAppIcon
import com.example.pathfinder_vpn.core.model.isActive
import kotlinx.coroutines.flow.combine
import com.example.pathfinder_vpn.tunnel.orchestrator.ConnectionManager
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Quick Settings toggle for the profile selected on Home. */
@AndroidEntryPoint
class VpnTileService : TileService() {
    @Inject lateinit var connectionManager: ConnectionManager
    @Inject lateinit var policy: ManagedPolicyRepository

    private var scope: CoroutineScope? = null

    @Inject lateinit var settings: SettingsRepository

    override fun onStartListening() {
        scope = MainScope().also {
            it.launch {
                combine(connectionManager.state, settings.settings, policy.policy) { state, settings, policy ->
                    render(state, effectiveAppIcon(settings, policy))
                }.collect {}
            }
        }
    }

    override fun onStopListening() {
        scope?.cancel()
        scope = null
    }

    override fun onClick() {
        when (connectionManager.state.value) {
            TunnelState.Disconnected, is TunnelState.Error ->
                // The consent dialog needs an activity, so a first connection goes through the app.
                if (VpnService.prepare(this) == null) connectionManager.connectDefault() else openApp()
            // Disconnect not allowed: the app explains why.
            else -> if (policy.policy.value.allowUserDisconnect) connectionManager.disconnect() else openApp()
        }
    }

    private fun render(state: TunnelState, icon: AppIcon) {
        val tile = qsTile ?: return
        val discreet = icon != AppIcon.DEFAULT
        tile.state = if (state.isActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = icon.label
        tile.icon = Icon.createWithResource(this, if (discreet) R.drawable.ic_notification_neutral else R.drawable.ic_stat_vpn)
        tile.subtitle = if (discreet) (if (state.isActive) "On" else "Off") else state.label()
        tile.updateTile()
    }

    @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            startActivityAndCollapse(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
