package com.example.pathfinder_vpn.widget

import androidx.compose.ui.res.stringResource
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.glance.color.ColorProvider as DayNight
import androidx.glance.material3.ColorProviders
import com.example.pathfinder_vpn.core.designsystem.ConnectedDark
import com.example.pathfinder_vpn.core.designsystem.ConnectedLight
import com.example.pathfinder_vpn.core.designsystem.ConnectingDark
import com.example.pathfinder_vpn.core.designsystem.ConnectingLight
import com.example.pathfinder_vpn.core.designsystem.DisconnectedDark
import com.example.pathfinder_vpn.core.designsystem.DisconnectedLight
import com.example.pathfinder_vpn.core.designsystem.ErrorDark
import com.example.pathfinder_vpn.core.designsystem.ErrorLight
import com.example.pathfinder_vpn.core.designsystem.Mist50
import com.example.pathfinder_vpn.core.designsystem.Navy500
import com.example.pathfinder_vpn.core.designsystem.Navy700
import com.example.pathfinder_vpn.core.designsystem.Navy900
import com.example.pathfinder_vpn.core.designsystem.Steel300
import androidx.compose.ui.graphics.Color
import com.example.pathfinder_vpn.core.designsystem.PathfinderDarkColors
import com.example.pathfinder_vpn.core.designsystem.PathfinderLightColors
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.Button
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import kotlinx.coroutines.flow.first

/** Small (1x1, 2x1): status dot and a short label; a tap connects or disconnects. */
class StatusWidget : VpnWidget() {
    @Composable
    override fun Content(state: WidgetState) {
        val context = LocalContext.current
        val modifier = background().padding(8.dp).clickable(toggle(context, state))
        if (LocalSize.current.width < 100.dp) {
            Column(modifier, verticalAlignment = Alignment.CenterVertically, horizontalAlignment = Alignment.CenterHorizontally) {
                StatusDot(state.status, 16)
                Spacer(GlanceModifier.height(4.dp))
                Text(state.label, style = textStyle(11), maxLines = 1)
            }
        } else {
            Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalAlignment = Alignment.CenterHorizontally) {
                StatusDot(state.status, 12)
                Spacer(GlanceModifier.width(8.dp))
                Text(state.label, style = textStyle(14, bold = true), maxLines = 1)
            }
        }
    }
}

/** Medium (2x2, 4x1): status, the profile, Connect/Disconnect and Reconnect. */
class ControlWidget : VpnWidget() {
    @Composable
    override fun Content(state: WidgetState) {
        if (LocalSize.current.height < 100.dp) {
            Row(background().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(GlanceModifier.defaultWeight()) { Status(state) }
                Buttons(state)
            }
        } else {
            Column(background().padding(12.dp)) {
                Status(state)
                Spacer(GlanceModifier.defaultWeight())
                Buttons(state)
            }
        }
    }
}

/** Large (4x2+): status and the profiles and groups to switch to, unless the policy forbids it. */
class ProfilesWidget : VpnWidget() {
    @Composable
    override fun Content(state: WidgetState) {
        val context = LocalContext.current
        Column(background().padding(12.dp)) {
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(GlanceModifier.defaultWeight()) { Status(state) }
                ToggleButton(state)
            }
            Spacer(GlanceModifier.height(8.dp))
            when {
                !state.canSwitch -> Text(stringResource(R.string.wgt_your_organization_chose_this_connection), style = textStyle(12))
                state.items.isEmpty() -> Text(stringResource(R.string.wgt_no_profiles_yet_add_one_in), style = textStyle(12))
                else -> LazyColumn(GlanceModifier.fillMaxWidth().defaultWeight()) {
                    items(state.items, itemId = { it.key.hashCode().toLong() }) { item ->
                        val current = item.key == state.currentKey
                        val action = if (context.hasConsent()) {
                            actionRunCallback<SelectAction>(actionParametersOf(TargetKey to item.key))
                        } else {
                            openApp(context)
                        }
                        Column(
                            GlanceModifier.fillMaxWidth().padding(vertical = 2.dp),
                        ) {
                            Column(
                                GlanceModifier.fillMaxWidth().cornerRadius(8.dp)
                                    .background(if (current) CurrentRow else OtherRow)
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                                    .clickable(action),
                            ) {
                                Text(item.name, style = textStyle(14, bold = current), maxLines = 1)
                                Text(item.kind, style = textStyle(11), maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Shared by the three widgets: Hilt data in, one composition per widget. */
abstract class VpnWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = context.widgetData()
        val initial = data.state.first()
        provideContent {
            val state by data.state.collectAsState(initial)
            GlanceTheme(colors = Brand) { Content(state) }
        }
    }

    @Composable
    internal abstract fun Content(state: WidgetState)
}

class StatusWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = StatusWidget()
}

class ControlWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ControlWidget()
}

class ProfilesWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ProfilesWidget()
}

@Composable
private fun background(): GlanceModifier =
    GlanceModifier.fillMaxSize().appWidgetBackground().cornerRadius(16.dp).background(WidgetBackground)

@Composable
private fun textStyle(size: Int, bold: Boolean = false) = TextStyle(
    color = GlanceTheme.colors.onSurface,
    fontSize = size.sp,
    fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
)

@Composable
private fun StatusDot(status: WidgetStatus, size: Int) {
    val color = when (status) {
        WidgetStatus.CONNECTED -> DayNight(ConnectedLight, ConnectedDark)
        WidgetStatus.CONNECTING, WidgetStatus.FAILING_OVER -> DayNight(ConnectingLight, ConnectingDark)
        WidgetStatus.BLOCKED, WidgetStatus.ERROR -> DayNight(ErrorLight, ErrorDark)
        WidgetStatus.OFF -> DayNight(DisconnectedLight, DisconnectedDark)
    }
    Image(
        provider = ImageProvider(R.drawable.widget_dot),
        contentDescription = null,
        modifier = GlanceModifier.size(size.dp),
        colorFilter = ColorFilter.tint(color),
    )
}

// Brand colors (core/designsystem), following the launcher's light or dark mode.
private val Brand = ColorProviders(light = PathfinderLightColors, dark = PathfinderDarkColors)
private val WidgetBackground = DayNight(Mist50, Navy900)
// Layered tones (no borders in Glance): the current target one step stronger than the others.
private val OtherRow = DayNight(Color.White, Navy700)
private val CurrentRow = DayNight(Steel300, Navy500)

@Composable
private fun Status(state: WidgetState) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusDot(state.status, 12)
        Spacer(GlanceModifier.width(8.dp))
        Text(state.label, style = textStyle(14, bold = true), maxLines = 1)
    }
    state.name?.let { Text(it, style = textStyle(13), maxLines = 1) }
    state.error?.let { Text(it, style = textStyle(11), maxLines = 2) }
}

/** Side by side when there is room, else stacked (a 2x2 widget is too narrow for both). */
@Composable
private fun Buttons(state: WidgetState) {
    val context = LocalContext.current
    val reconnect = if (context.hasConsent()) actionRunCallback<ReconnectAction>() else openApp(context)
    if (LocalSize.current.width >= 240.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ToggleButton(state)
            if (state.active) {
                Spacer(GlanceModifier.width(8.dp))
                Button(stringResource(R.string.wgt_reconnect), onClick = reconnect)
            }
        }
    } else {
        Column(GlanceModifier.fillMaxWidth()) {
            ToggleButton(state, GlanceModifier.fillMaxWidth())
            if (state.active) {
                Spacer(GlanceModifier.height(6.dp))
                Button(stringResource(R.string.wgt_reconnect), onClick = reconnect, modifier = GlanceModifier.fillMaxWidth())
            }
        }
    }
}

/** Hidden while connected if the user may not disconnect. */
@Composable
private fun ToggleButton(state: WidgetState, modifier: GlanceModifier = GlanceModifier) {
    if (state.active && !state.canDisconnect) return
    Button(if (state.active) stringResource(R.string.wgt_disconnect) else stringResource(R.string.wgt_connect), onClick = toggle(LocalContext.current, state), modifier = modifier)
}

/** Without consent (or when disconnecting is not allowed) only the app can help. */
private fun toggle(context: Context, state: WidgetState): Action = when {
    state.active && !state.canDisconnect -> openApp(context)
    !state.active && !context.hasConsent() -> openApp(context)
    else -> actionRunCallback<ToggleAction>()
}

private fun openApp(context: Context): Action =
    context.launchIntent()?.let { actionStartActivity(it) } ?: actionRunCallback<ToggleAction>()
