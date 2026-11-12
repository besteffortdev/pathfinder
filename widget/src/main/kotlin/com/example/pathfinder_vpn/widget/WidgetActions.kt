package com.example.pathfinder_vpn.widget

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.util.Log
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.groupId
import com.example.pathfinder_vpn.core.model.isActive
import com.example.pathfinder_vpn.core.model.TunnelState

/*
 * Widget buttons (design section 10.3). The widgets only offer these while VPN consent is granted
 * and the policy allows them (otherwise a tap opens the app); each one checks again, since the
 * widget may have been drawn before consent was revoked or the policy changed.
 */

internal val TargetKey = ActionParameters.Key<String>("target")

/** Connect to the selected target, or disconnect: the same as the Quick Settings tile. */
internal class ToggleAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val data = context.widgetData()
        val manager = data.connectionManager
        if (manager.state.value.isActive) {
            if (data.policy.policy.value.allowUserDisconnect) manager.disconnect() else context.openApp()
        } else if (context.hasConsent()) {
            manager.connectDefault()
        } else {
            context.openApp()
        }
    }
}

/** Restart the running session from its first profile, or connect if nothing runs. */
internal class ReconnectAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        if (!context.hasConsent()) return context.openApp()
        val manager = context.widgetData().connectionManager
        when (val state = manager.state.value) {
            is TunnelState.Connected -> manager.connect(state.groupId?.let(ConnectTarget::Group) ?: ConnectTarget.Single(state.profileId))
            is TunnelState.Connecting -> manager.connect(state.groupId?.let(ConnectTarget::Group) ?: ConnectTarget.Single(state.profileId))
            else -> manager.connectDefault()
        }
    }
}

/** Large widget: make a profile or group the default and connect to it. */
internal class SelectAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val data = context.widgetData()
        if (!data.policy.policy.value.allowProfileSwitch) return
        val target = parameters[TargetKey]?.let(ConnectTarget::parse) ?: return
        data.settings.setDefaultTarget(target)
        if (context.hasConsent()) data.connectionManager.connect(target) else context.openApp()
    }
}

internal fun Context.hasConsent() = VpnService.prepare(this) == null

/** The launcher entry, or the App info entry while the launcher entry is hidden. */
internal fun Context.launchIntent(): Intent? = packageManager.getLaunchIntentForPackage(packageName)
    ?: Intent(Intent.ACTION_APPLICATION_PREFERENCES).setPackage(packageName)

private fun Context.openApp() {
    val intent = launchIntent()?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return
    try {
        startActivity(intent)
    } catch (e: RuntimeException) { // a background start the system refused
        Log.w("WidgetActions", "could not open the app: ${e.message}")
    }
}
