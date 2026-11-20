package com.example.pathfinder_vpn.feature.wizard

import com.example.pathfinder_vpn.core.designsystem.appString
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.ZerotierIds

/** The ZeroTier form: a network to join and what to accept from it. */
data class ZerotierForm(
    val networkId: String = "",
    val allowDefault: Boolean = false,
    val allowDns: Boolean = true,
    val allowGlobal: Boolean = false,
    /** Base64 planet file (own root servers); empty: ZeroTier's. */
    val planet: String = "",
    /** One moon per line or comma: "worldId" or "worldId:seed". */
    val moons: String = "",
) {
    private val moonList get() = moons.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }

    /** Why Next is not possible yet, or null. */
    val missing: String?
        get() = when {
            networkId.isBlank() -> appString(R.string.wizard_zt_enter_network_id)
            ZerotierIds.networkId(networkId) == null -> appString(R.string.wizard_zt_network_id_format)
            planet.isNotBlank() && ZerotierIds.planet(planet.filterNot(Char::isWhitespace)) == null -> appString(R.string.wizard_zt_planet_format)
            moonList.any { ZerotierIds.moon(it) == null } -> appString(R.string.wizard_zt_moon_format)
            else -> null
        }

    val suggestedName: String get() = "ZeroTier ${networkId.trim().lowercase()}"

    fun toSettings() = ProtocolSettings.Zerotier(
        networkId = ZerotierIds.networkId(networkId)!!,
        allowDefault = allowDefault,
        allowGlobal = allowGlobal,
        allowDns = allowDns,
        planet = planet.filterNot(Char::isWhitespace).ifEmpty { null },
        moons = moonList.map { it.lowercase() },
    )

    companion object {
        fun from(s: ProtocolSettings.Zerotier) = ZerotierForm(
            networkId = s.networkId,
            allowDefault = s.allowDefault,
            allowDns = s.allowDns,
            allowGlobal = s.allowGlobal,
            planet = s.planet.orEmpty(),
            moons = s.moons.joinToString("\n"),
        )
    }
}
