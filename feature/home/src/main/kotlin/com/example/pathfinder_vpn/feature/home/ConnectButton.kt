package com.example.pathfinder_vpn.feature.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.example.pathfinder_vpn.core.designsystem.fontScaleAtMost
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.pathfinder_vpn.core.designsystem.CompassNeedle
import com.example.pathfinder_vpn.core.designsystem.LocalVpnStatusColors

internal enum class HeroState { OFF, CONNECTING, CONNECTED }

private val Diameter = 200.dp
private val Halo = 10.dp

/**
 * The home screen's Connect button (style guide section 6): navy with a ring when off, an amber
 * arc sweeping round and a settling needle while connecting, amber with a teal halo when connected.
 */
@Composable
internal fun ConnectButton(
    state: HeroState,
    label: String,
    actionLabel: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val status = LocalVpnStatusColors.current
    val connected = state == HeroState.CONNECTED
    val fill by animateColorAsState(if (connected) colors.primaryContainer else colors.surfaceVariant, tween(300, easing = FastOutSlowInEasing), label = "fill")
    val needle by animateColorAsState(if (connected) colors.onPrimaryContainer else colors.onSurfaceVariant, tween(300, easing = FastOutSlowInEasing), label = "needle")
    val halo by animateColorAsState(if (connected) status.connected.copy(alpha = 0.3f) else Color.Transparent, tween(300, easing = FastOutSlowInEasing), label = "halo")
    val ring = colors.outline

    Box(modifier.size(Diameter + Halo * 2), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val radius = Diameter.toPx() / 2
            drawCircle(halo, radius = radius + Halo.toPx() / 2, style = Stroke(Halo.toPx()))
            drawCircle(fill, radius = radius)
            if (!connected) drawCircle(ring, radius = radius - 1.dp.toPx(), style = Stroke(2.dp.toPx()))
        }
        if (state == HeroState.CONNECTING) SweepingArc(status.connecting)
        Column(
            modifier = Modifier
                .size(Diameter)
                .clip(CircleShape)
                .clickable(enabled = enabled, role = Role.Button, onClickLabel = actionLabel, onClick = onClick)
                .semantics { contentDescription = label }
                .alpha(if (enabled) 1f else 0.5f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        ) {
            val rotation = if (state == HeroState.CONNECTING) settlingRotation() else 0f
            CompassNeedle(needle, Modifier.size(width = 60.dp, height = 96.dp), rotation = rotation, hub = fill)
            // Capped and wrapped: at 200% "Tap to disconnect" was wider than the circle that clips it.
            Text(
                label,
                style = MaterialTheme.typography.labelLarge.fontScaleAtMost(1.3f),
                color = needle,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 28.dp),
            )
        }
    }
}

/** Indeterminate arc round the button, one turn per 1.2 s. */
@Composable
private fun SweepingArc(color: Color) {
    val turn by rememberInfiniteTransition(label = "sweep").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing)),
        label = "turn",
    )
    Canvas(Modifier.size(Diameter)) {
        val stroke = 3.dp.toPx()
        drawArc(
            color = color,
            startAngle = turn - 90f,
            sweepAngle = 100f,
            useCenter = false,
            topLeft = androidx.compose.ui.geometry.Offset(stroke / 2, stroke / 2),
            size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
            style = Stroke(stroke, cap = StrokeCap.Round),
        )
    }
}

/** A compass looking for north: swings that die down, then again. */
@Composable
private fun settlingRotation(): Float {
    val angle by rememberInfiniteTransition(label = "settle").animateFloat(
        initialValue = 0f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            keyframes {
                durationMillis = 2400
                0f at 0 using FastOutSlowInEasing
                32f at 450 using FastOutSlowInEasing
                -20f at 950 using FastOutSlowInEasing
                11f at 1400 using FastOutSlowInEasing
                -5f at 1800 using FastOutSlowInEasing
                0f at 2400
            },
            repeatMode = RepeatMode.Restart,
        ),
        label = "angle",
    )
    return angle
}
