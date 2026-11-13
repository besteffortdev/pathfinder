package com.example.pathfinder_vpn.core.model

import kotlinx.serialization.Serializable

/** Connect or disconnect by the network the device is on (Settings → Automatic connection). */
@Serializable
data class NetworkRules(
    /** Connect on a Wi-Fi network that is not in [trustedSsids]. */
    val untrustedWifi: Boolean = false,
    /** Connect on mobile data. */
    val mobileData: Boolean = false,
    /** Disconnect on a Wi-Fi network in [trustedSsids]. */
    val disconnectOnTrusted: Boolean = false,
    /** Wi-Fi names (SSIDs), exactly as the network shows them. */
    val trustedSsids: List<String> = emptyList(),
) {
    val active: Boolean get() = untrustedWifi || mobileData || disconnectOnTrusted

    /** Telling trusted from untrusted Wi-Fi needs the network's name, which Android gives only with location access. */
    val needsWifiNames: Boolean get() = (untrustedWifi || disconnectOnTrusted) && trustedSsids.isNotEmpty()

    fun trusts(ssid: String) = trustedSsids.any { it == ssid }
}

/** The network apps use, outside the VPN. */
sealed interface UnderlyingNetwork {
    /** [ssid] is null when Android hides it (no location access, or location off). */
    data class Wifi(val ssid: String?) : UnderlyingNetwork
    data object Mobile : UnderlyingNetwork
    /** Ethernet, USB tethering and the like: never acted on. */
    data object Other : UnderlyingNetwork
    data object None : UnderlyingNetwork
}

enum class RuleAction { CONNECT, DISCONNECT, NONE }

/**
 * What the rules ask for on [network]. A Wi-Fi network whose name is hidden counts as untrusted:
 * connecting by mistake is safer than staying unprotected.
 */
fun NetworkRules.decide(network: UnderlyingNetwork): RuleAction = when (network) {
    is UnderlyingNetwork.Wifi -> when {
        network.ssid != null && trusts(network.ssid) -> if (disconnectOnTrusted) RuleAction.DISCONNECT else RuleAction.NONE
        untrustedWifi -> RuleAction.CONNECT
        else -> RuleAction.NONE
    }
    UnderlyingNetwork.Mobile -> if (mobileData) RuleAction.CONNECT else RuleAction.NONE
    UnderlyingNetwork.Other, UnderlyingNetwork.None -> RuleAction.NONE
}

/** Each managed key replaces its user setting; a managed list of trusted names replaces the user's. */
fun effectiveNetworkRules(settings: AppSettings, policy: ManagedPolicy): NetworkRules {
    val user = settings.networkRules
    return NetworkRules(
        untrustedWifi = policy.autoConnectUntrustedWifi ?: user.untrustedWifi,
        mobileData = policy.autoConnectMobileData ?: user.mobileData,
        disconnectOnTrusted = policy.disconnectOnTrustedWifi ?: user.disconnectOnTrusted,
        trustedSsids = policy.trustedWifiSsids ?: user.trustedSsids,
    )
}

/** Android reports SSIDs in quotes, or "<unknown ssid>" when it hides them. */
fun normalizeSsid(raw: String?): String? {
    val value = raw?.trim() ?: return null
    if (value.isEmpty() || value == "<unknown ssid>") return null
    return if (value.length >= 2 && value.startsWith('"') && value.endsWith('"')) value.substring(1, value.length - 1) else value
}
