package com.example.pathfinder_vpn.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.example.pathfinder_vpn.core.designsystem.fontScaleAtMost
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.example.pathfinder_vpn.core.model.Protocol

/**
 * A badge per protocol: a short code in the brand's layered navy (one color for all, as the style
 * guide allows no extra brand colors). The projects' own logos are trademarks, so they are not
 * used. The row's text already names the protocol, so screen readers skip the badge, and the code
 * grows at most 1.3x with the font size: "OVPN" stays readable at 200%.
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
        // At least 40 dp, wider when the code needs it: a fixed box cut "OVPN" to "OVP" at 200%.
        modifier = modifier.sizeIn(minWidth = 40.dp, minHeight = 40.dp)
            .background(colors.secondaryContainer, MaterialTheme.shapes.small)
            .padding(horizontal = 4.dp)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Text(code, color = colors.onSecondaryContainer, style = MaterialTheme.typography.labelSmall.fontScaleAtMost(1.3f), maxLines = 1)
    }
}
