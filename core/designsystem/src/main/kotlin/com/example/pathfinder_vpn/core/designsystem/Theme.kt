package com.example.pathfinder_vpn.core.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

val PathfinderDarkColors = darkColorScheme(
    primary = Amber500,
    onPrimary = Navy900,
    primaryContainer = Amber500,
    onPrimaryContainer = Navy900,
    secondary = Steel100,
    onSecondary = Navy900,
    secondaryContainer = Navy500,
    onSecondaryContainer = Steel100,
    tertiary = ConnectedDark,
    onTertiary = Navy900,
    background = Navy900,
    onBackground = Steel100,
    surface = Navy900,
    onSurface = Steel100,
    surfaceVariant = Navy700,
    onSurfaceVariant = Steel400,
    surfaceContainerLowest = Navy900,
    surfaceContainerLow = Navy700,
    surfaceContainer = Navy700,
    surfaceContainerHigh = Navy600,
    surfaceContainerHighest = Navy600,
    outline = Steel500,
    outlineVariant = Navy700,
    error = ErrorDark,
    onError = Color(0xFF690005),
)

val PathfinderLightColors = lightColorScheme(
    primary = Amber900, // text/icon-safe amber
    onPrimary = Color.White,
    primaryContainer = Amber500, // the Connect button
    onPrimaryContainer = Navy900,
    secondary = Navy700,
    onSecondary = Steel100,
    secondaryContainer = Steel100,
    onSecondaryContainer = Navy900,
    tertiary = ConnectedLight,
    onTertiary = Color.White,
    background = Mist50,
    onBackground = Navy900,
    surface = Color.White,
    onSurface = Navy900,
    surfaceVariant = Steel100,
    onSurfaceVariant = Slate600,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Mist50,
    surfaceContainer = Steel100,
    surfaceContainerHigh = Steel200,
    surfaceContainerHighest = Steel200,
    outline = Slate600,
    outlineVariant = Steel100,
    error = ErrorLight,
    onError = Color.White,
)

val PathfinderShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp), // chips, text fields
    medium = RoundedCornerShape(16.dp), // cards, profile rows
    large = RoundedCornerShape(24.dp), // bottom sheets, dialogs
    extraLarge = RoundedCornerShape(32.dp),
)

/** Colors of the VPN states; always shown with a label, never alone. */
@Immutable
data class VpnStatusColors(
    val connected: Color,
    val connecting: Color,
    val disconnected: Color,
    val error: Color,
)

private val DarkStatus = VpnStatusColors(ConnectedDark, ConnectingDark, DisconnectedDark, ErrorDark)
private val LightStatus = VpnStatusColors(ConnectedLight, ConnectingLight, DisconnectedLight, ErrorLight)

val LocalVpnStatusColors = staticCompositionLocalOf { DarkStatus }

/**
 * Compass Shield theme (icon&style/PATHFINDER_VPN_STYLE.md). Brand colors are fixed: no dynamic
 * (Material You) color, it would replace the brand.
 */
@Composable
fun PathfinderTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalVpnStatusColors provides if (darkTheme) DarkStatus else LightStatus) {
        MaterialTheme(
            colorScheme = if (darkTheme) PathfinderDarkColors else PathfinderLightColors,
            typography = PathfinderTypography,
            shapes = PathfinderShapes,
            content = content,
        )
    }
}
