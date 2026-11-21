package com.example.pathfinder_vpn.core.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.isSpecified

/**
 * This style, growing at most [max] times with the system font size. Only for text inside a
 * fixed shape (the connect button, the protocol badge), which would otherwise be clipped at 200%;
 * text in normal layouts keeps the full scale.
 */
@Composable
fun TextStyle.fontScaleAtMost(max: Float): TextStyle {
    val scale = LocalDensity.current.fontScale
    if (scale <= max) return this
    val factor = max / scale
    return copy(
        fontSize = if (fontSize.isSpecified) fontSize * factor else fontSize,
        lineHeight = if (lineHeight.isSpecified) lineHeight * factor else lineHeight,
    )
}
