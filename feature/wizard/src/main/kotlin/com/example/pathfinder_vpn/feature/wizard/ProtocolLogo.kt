package com.example.pathfinder_vpn.feature.wizard

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.example.pathfinder_vpn.core.model.Protocol

/** The protocol's official logo, null when it has none (IKEv2 and SSL VPN are standards, not brands). */
private fun Protocol.logo(): Int? = when (this) {
    Protocol.WIREGUARD -> R.drawable.logo_wireguard
    Protocol.OPENVPN -> R.drawable.logo_openvpn
    Protocol.NETBIRD -> R.drawable.logo_netbird
    Protocol.TAILSCALE -> R.drawable.logo_tailscale
    else -> null
}

/**
 * The logo on a white disc, so its own colors stay readable on any button; protocols without
 * one get an empty space of the same size, which keeps the labels aligned.
 */
@Composable
internal fun ProtocolLogo(protocol: Protocol, enabled: Boolean = true) {
    val logo = protocol.logo()
    Box(
        modifier = Modifier
            .size(32.dp)
            .alpha(if (enabled) 1f else 0.38f)
            .clip(CircleShape)
            .then(if (logo != null) Modifier.background(Color.White) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (logo != null) Image(painterResource(logo), contentDescription = null, modifier = Modifier.padding(4.dp).size(24.dp))
    }
}
