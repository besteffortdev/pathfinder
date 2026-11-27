package com.pathfinder.vpn.config.format

// Knox VPN framework profiles (app/knox-vpn-research.md). An MDM creates them with the Knox SDK and Knox hands
// the JSON to IKnoxVpnService.createConnection. Knox keeps "profile_attribute" and "knox"; the "vendor" object
// "PathfinderVpnConnection" is one profile in the provisioning file's profile format, without "id" and "name":
// the name is profile_attribute.profileName and the id is derived from it, because every later Knox call
// (start, stop, remove, state) names the profile only by that name.

import com.pathfinder.vpn.core.model.ProfileSource
import com.pathfinder.vpn.core.model.Protocol
import com.pathfinder.vpn.core.model.SecretRef
import com.pathfinder.vpn.core.model.SplitTunnel
import com.pathfinder.vpn.core.model.label
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

enum class KnoxRouteType { SYSTEM, PER_APP }

enum class KnoxConnectionType { KEEP_ON, ON_DEMAND }

/** A Knox profile read from KNOX_VPN_PARAMETERS, with the Pathfinder profile its vendor object describes. */
data class KnoxVpnProfile(
    val profileName: String,
    val host: String,
    /** PER_APP: Knox chooses the apps, so the profile's own app list is cleared. */
    val routeType: KnoxRouteType,
    /** uidpid_search_enabled: Knox prepends a 4-byte uid and a 4-byte pid to every packet read from the tun. */
    val packetMetadata: Boolean,
    val connectionType: KnoxConnectionType,
    val chaining: Boolean,
    val draft: ProfileDraft,
    val warnings: List<String>,
)

object KnoxVpnProfiles {
    const val ROOT = "KNOX_VPN_PARAMETERS"
    const val VENDOR_KEY = "PathfinderVpnConnection"

    /** Mesh engines bring their own interface and routes; Knox's per-app routing is untested with them. */
    private val REFUSED = setOf(Protocol.NETBIRD, Protocol.TAILSCALE, Protocol.ZEROTIER)

    /** The stored profile's id for a Knox profile name: stable, and valid as a provisioning id. */
    fun profileId(profileName: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(profileName.trim().toByteArray())
        return "knox-" + digest.take(8).joinToString("") { "%02x".format(it) }
    }

    fun parse(
        text: String,
        source: ProfileSource,
        now: Instant,
        newRef: () -> SecretRef = { SecretRef(UUID.randomUUID().toString()) },
    ): Result<KnoxVpnProfile> = try {
        Result.success(read(text, source, now, newRef))
    } catch (e: ProvisioningException) {
        Result.failure(e)
    }

    private fun read(text: String, source: ProfileSource, now: Instant, newRef: () -> SecretRef): KnoxVpnProfile {
        val root = try {
            Json.parseToJsonElement(text.removePrefix("﻿")) as? JsonObject
        } catch (e: IllegalArgumentException) {
            null
        } ?: fail("Not a Knox VPN profile: expected a JSON object")
        val params = root[ROOT].obj(ROOT) ?: fail("Not a Knox VPN profile: '$ROOT' is missing")
        val attrs = params["profile_attribute"].obj("profile_attribute") ?: fail("'profile_attribute' is missing")
        val knox = params["knox"].obj("knox") ?: JsonObject(emptyMap())
        val vendor = params["vendor"].obj("vendor")?.get(VENDOR_KEY).obj("vendor.$VENDOR_KEY")
            ?: fail("'vendor.$VENDOR_KEY' is missing: it holds the Pathfinder profile")

        val name = attrs.string("profileName")?.trim()?.takeIf { it.isNotEmpty() } ?: fail("'profile_attribute.profileName' is missing")
        val host = attrs.string("host")?.trim().orEmpty()
        val routeType = when (attrs.int("vpn_route_type") ?: 0) {
            0 -> KnoxRouteType.SYSTEM
            1 -> KnoxRouteType.PER_APP
            else -> fail("'profile_attribute.vpn_route_type' must be 0 (system) or 1 (per app)")
        }
        val connectionType = when (knox.string("ConnectionType")?.lowercase() ?: "keepon") {
            "keepon" -> KnoxConnectionType.KEEP_ON
            "ondemand" -> KnoxConnectionType.ON_DEMAND
            else -> fail("'knox.ConnectionType' must be \"keepon\" or \"ondemand\"")
        }

        val warnings = mutableListOf<String>()
        if ("id" in vendor || "name" in vendor) {
            warnings += "vendor.$VENDOR_KEY: 'id' and 'name' are ignored; the name is profile_attribute.profileName"
        }
        val file = buildJsonObject {
            put("format", ProvisioningParser.FORMAT)
            put("version", ProvisioningParser.VERSION)
            putJsonObject("encryption") { put("alg", "none") }
            putJsonObject("payload") {
                putJsonArray("profiles") {
                    add(JsonObject(vendor + mapOf("id" to JsonPrimitive(profileId(name)), "name" to JsonPrimitive(name))))
                }
            }
        }
        val parsed = ProvisioningParser.parse(file.toString(), source, now, newRef).getOrThrow()
        var draft = parsed.profiles.singleOrNull()
            ?: fail("vendor.$VENDOR_KEY: " + parsed.errors.joinToString("; ").ifEmpty { "not a valid profile" })
        warnings += parsed.warnings
        val profile = draft.profile
        if (profile.protocol in REFUSED) fail("${profile.protocol.label()} profiles can't come from Knox yet")
        val apps = profile.network.splitTunnel
        if (routeType == KnoxRouteType.PER_APP && apps.appMode != SplitTunnel.AppMode.ALL) {
            warnings += "network.splitTunnel: the app list is ignored, Knox chooses the apps of a per-app profile"
            val network = profile.network.copy(splitTunnel = apps.copy(appMode = SplitTunnel.AppMode.ALL, packages = emptyList()))
            draft = draft.copy(profile = profile.copy(network = network))
        }
        return KnoxVpnProfile(
            profileName = name,
            host = host,
            routeType = routeType,
            packetMetadata = (knox.int("uidpid_search_enabled") ?: 0) == 1,
            connectionType = connectionType,
            chaining = (knox.int("chaining_enabled") ?: -1) == 1,
            draft = draft,
            warnings = warnings,
        )
    }

    private fun JsonElement?.obj(where: String): JsonObject? = when (this) {
        null -> null
        is JsonObject -> this
        else -> fail("'$where' must be a JSON object")
    }

    private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content

    /** Knox consoles send these as numbers or as numeric strings. */
    private fun JsonObject.int(key: String): Int? = string(key)?.let { it.trim().toIntOrNull() ?: fail("'$key' must be a number") }
}
