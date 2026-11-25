package com.pathfinder.vpn.core.designsystem

import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em

/** Top app bar in the background color, no shadow or scroll tint (style guide section 6). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PathfinderTopBar(
    title: @Composable () -> Unit,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    val background = MaterialTheme.colorScheme.background
    TopAppBar(
        // Titles grow at most 1.3x: at 200% "Connection history" broke mid-word between Back and Clear.
        title = { ProvideTextStyle(LocalTextStyle.current.fontScaleAtMost(1.3f)) { title() } },
        navigationIcon = navigationIcon,
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = background, scrolledContainerColor = background),
    )
}

/**
 * The lockup: the shield, then "Pathfinder" over a spaced-out "VPN". Only the shield when the
 * space is narrower than the lockup (large font sizes widen the top bar's actions), rather than a
 * clipped "Pathfind".
 */
@Composable
fun Wordmark(modifier: Modifier = Modifier) {
    // A logo: fixed size (dp, not sp), else 200% font size broke it into "Path / find / er".
    val size = with(LocalDensity.current) { 20.dp.toSp() }
    BoxWithConstraints(modifier) {
        val full = maxWidth >= 140.dp
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Image(painterResource(R.drawable.pathfinder_mark), contentDescription = null, modifier = Modifier.height(36.dp))
            if (full) Column {
                Text(
                    "Pathfinder",
                    fontFamily = SpaceGrotesk,
                    fontWeight = FontWeight.Bold,
                    fontSize = size,
                    lineHeight = size,
                    letterSpacing = (-0.027).em,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    "VPN",
                    fontFamily = SpaceGrotesk,
                    fontWeight = FontWeight.Medium,
                    fontSize = size * 0.4f,
                    lineHeight = size * 0.5f,
                    letterSpacing = 0.27.em,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/**
 * The compass needle glyph, the app's motion motif: north half in [color], south half dimmer,
 * turned by [rotation] degrees.
 */
@Composable
fun CompassNeedle(color: Color, modifier: Modifier = Modifier, rotation: Float = 0f, hub: Color = Color.Transparent) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val cx = w / 2
        val cy = h / 2
        val half = w * 0.17f
        rotate(rotation) {
            drawPath(Path().apply { moveTo(cx, 0f); lineTo(cx + half, cy); lineTo(cx - half, cy); close() }, color)
            drawPath(Path().apply { moveTo(cx - half, cy); lineTo(cx, h); lineTo(cx + half, cy); close() }, color.copy(alpha = color.alpha * 0.45f))
            if (hub != Color.Transparent) drawCircle(hub, radius = w * 0.06f, center = Offset(cx, cy))
        }
    }
}

/** The few icons the app needs, drawn here rather than pulling in an icon library. */
/**
 * Material's switch with a visible "off" state: by default the unchecked thumb uses `outline`, which
 * the brand palette sets to the same color as the track (`surfaceContainerHighest`), so it vanished.
 */
@Composable
fun PathfinderSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors = SwitchDefaults.colors(
            uncheckedThumbColor = colors.onSurfaceVariant,
            uncheckedBorderColor = colors.onSurfaceVariant,
            uncheckedTrackColor = colors.surfaceContainerHighest,
        ),
    )
}

object PathfinderIcons {
    /** Three vertical dots: the overflow ("More") menu. */
    val MoreVert: ImageVector by lazy {
        ImageVector.Builder("MoreVert", 24.dp, 24.dp, 24f, 24f).apply {
            listOf(5f, 12f, 19f).forEach { y ->
                path(fill = SolidColor(Color.Black)) {
                    moveTo(12f, y - 2f)
                    arcTo(2f, 2f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 12f, y1 = y + 2f)
                    arcTo(2f, 2f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 12f, y1 = y - 2f)
                    close()
                }
            }
        }.build()
    }

    /** A chevron pointing down: a row that opens; rotate it 180° while open. */
    val ExpandMore: ImageVector by lazy {
        ImageVector.Builder("ExpandMore", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6f, 9f); lineTo(12f, 15f); lineTo(18f, 9f)
            }
        }.build()
    }

    /** A rounded plus. */
    val Add: ImageVector by lazy {
        ImageVector.Builder("Add", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 5f); lineTo(12f, 19f)
                moveTo(5f, 12f); lineTo(19f, 12f)
            }
        }.build()
    }
}
