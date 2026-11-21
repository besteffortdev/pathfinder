package com.example.pathfinder_vpn.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.example.pathfinder_vpn.core.model.Protocol

/**
 * A badge per protocol: a short code in the brand's layered navy (one color for all, as the style
 * guide allows no extra brand colors). The projects' own logos are trademarks, so they are not
 * used. The row's text already names the protocol, so screen readers skip the badge, and the code
 * grows at most 1.3x with the font size: "OVPN" at 200% would overflow the 40 dp box.
 */
@Composable
internal fun ProtocolIcon(protocol: Protocol, modifier: Modifier = Modifier) {
    val code = when (protocol) {
        Protocol.WIREGUARD -> "WG"
        Protocol.OPENVPN -> "OVPN"
        Protocol.IKEV2 -> "IKE"
        Protocol.SSL_VPN -> "SSL"
        Protocol.NETBIRD -> "NB"
        Protocol.TAILSCALE -> "TS"
        Protocol.ZEROTIER -> "ZT"
    }
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier.size(40.dp).background(colors.secondaryContainer, MaterialTheme.shapes.small).clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        val scale = LocalDensity.current.fontScale
        val style = MaterialTheme.typography.labelSmall
        Text(code, color = colors.onSecondaryContainer, style = style.copy(fontSize = style.fontSize * (minOf(scale, 1.3f) / scale)), maxLines = 1)
    }
}
