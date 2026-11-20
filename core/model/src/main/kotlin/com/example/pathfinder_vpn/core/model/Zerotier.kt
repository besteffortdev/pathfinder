package com.example.pathfinder_vpn.core.model

import java.util.Base64

/** ZeroTier identifiers, shared by the wizard, the provisioning file and the engine. */
object ZerotierIds {
    private val NETWORK_ID = Regex("[0-9a-fA-F]{16}")
    private val WORLD_ID = Regex("[0-9a-fA-F]{10}|[0-9a-fA-F]{16}")

    /** "8056c2e21c000001", ignoring spaces and case; null when it isn't one. */
    fun networkId(text: String): String? = text.filterNot(Char::isWhitespace).lowercase().takeIf { NETWORK_ID.matches(it) }

    fun networkIdValue(id: String): Long = java.lang.Long.parseUnsignedLong(id, 16)

    /** A moon: world id and seed (the seed defaults to the world id, as `zerotier-cli orbit`). */
    data class Moon(val worldId: Long, val seed: Long)

    fun moon(text: String): Moon? {
        val parts = text.trim().lowercase().split(':')
        if (parts.size > 2 || parts.any { !WORLD_ID.matches(it) }) return null
        val world = java.lang.Long.parseUnsignedLong(parts[0], 16)
        return Moon(world, parts.getOrNull(1)?.let { java.lang.Long.parseUnsignedLong(it, 16) } ?: world)
    }

    /** The planet file decoded, or null when [base64] isn't Base64 (a planet is a few hundred bytes). */
    fun planet(base64: String): ByteArray? =
        runCatching { Base64.getMimeDecoder().decode(base64.trim()) }.getOrNull()?.takeIf { it.size in 64..16_384 }

    /** Why these settings can't be used, or null. */
    fun problem(settings: ProtocolSettings.Zerotier): String? = when {
        networkId(settings.networkId) == null -> "The ZeroTier network ID must be 16 hex digits"
        settings.planet != null && planet(settings.planet) == null -> "The ZeroTier planet must be a Base64 planet file"
        settings.moons.any { moon(it) == null } -> "A ZeroTier moon must be a world id (10 or 16 hex digits), optionally followed by :seed"
        else -> null
    }

    /** "1a2b3c4d5e": the 10-digit device address shown in the controller. */
    fun address(value: Long): String = "%010x".format(value and 0xffffffffffL)
}
