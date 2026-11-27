package com.pathfinder.vpn.feature.wizard

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pathfinder.vpn.core.designsystem.Navy900
import com.pathfinder.vpn.core.designsystem.fontScaleAtMost
import com.pathfinder.vpn.core.model.Protocol

/** The protocol's official logo, null when it has none (IKEv2 and SSL VPN are standards, not brands). */
private fun Protocol.logo(): Int? = when (this) {
    Protocol.WIREGUARD -> R.drawable.logo_wireguard
    Protocol.OPENVPN -> R.drawable.logo_openvpn
    Protocol.NETBIRD -> R.drawable.logo_netbird
    Protocol.TAILSCALE -> R.drawable.logo_tailscale
    Protocol.ZEROTIER -> R.drawable.logo_zerotier
    else -> null
}

/**
 * The logo on a white disc, so its own colors stay readable on any button; protocols without
 * one get an empty space of the same size, which keeps the labels aligned.
 */
@Composable
internal fun ProtocolLogo(protocol: Protocol, enabled: Boolean = true) {
    val logo = protocol.logo()
    val word = protocol.word()
    Box(
        modifier = Modifier
            .size(32.dp)
            .alpha(if (enabled) 1f else 0.38f)
            .clip(CircleShape)
            .then(if (logo != null || word != null) Modifier.background(Color.White) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (logo != null) {
            Image(painterResource(logo), contentDescription = null, modifier = Modifier.padding(4.dp).size(24.dp))
        } else if (word != null) {
            // Fixed size: the word has to fit the disc whatever the font scale.
            Text(
                word.first,
                color = Navy900,
                maxLines = 1,
                modifier = Modifier.clearAndSetSemantics {}, // the button already says it
                style = MaterialTheme.typography.labelSmall
                    .copy(fontSize = word.second.sp, lineHeight = word.second.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp)
                    .fontScaleAtMost(1f),
            )
        }
    }
}

/** Standards have no logo: their name stands in, with a size that fits the disc. */
private fun Protocol.word(): Pair<String, Float>? = when (this) {
    Protocol.IKEV2 -> "IPsec" to 8.5f
    Protocol.SSL_VPN -> "SSL" to 11f
    else -> null
}

/** The provider's logo on the same white disc, sized for a button's start. */
@Composable
internal fun ProviderLogo(provider: ServerProvider) {
    val logo = when (provider) {
        ServerProvider.MULLVAD -> R.drawable.logo_mullvad
        ServerProvider.PROTON -> R.drawable.logo_proton_vpn
    }
    Box(Modifier.size(24.dp).clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
        Image(painterResource(logo), contentDescription = null, modifier = Modifier.size(20.dp))
    }
}
