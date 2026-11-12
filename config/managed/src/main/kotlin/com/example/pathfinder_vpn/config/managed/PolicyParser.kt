package com.example.pathfinder_vpn.config.managed

import com.example.pathfinder_vpn.core.model.ManagedPolicy
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.core.model.ThemeMode

data class ParsedPolicy(val policy: ManagedPolicy, val problems: List<String> = emptyList())

/**
 * Managed configuration bundle -> policy. Keys match app/src/main/res/xml/app_restrictions.xml.
 * A key the MDM did not set is absent, so it keeps the unmanaged default. A bad value is ignored
 * and reported, never fatal.
 */
object PolicyParser {
    const val PROVISIONING_PAYLOAD = "provisioning_payload"
    const val PROVISIONING_DIRECTORY = "provisioning_directory"
    const val DELETE_AFTER_IMPORT = "delete_after_import"
    const val DEFAULT_CONNECT_TARGET = "default_connect_target"
    const val AUTO_CONNECT_ON_BOOT = "auto_connect_on_boot"
    const val ALLOW_USER_PROFILES = "allow_user_profiles"
    const val ALLOW_PROFILE_SWITCH = "allow_profile_switch"
    const val ALLOW_USER_DISCONNECT = "allow_user_disconnect"
    const val ALLOWED_PROTOCOLS = "allowed_protocols"
    const val THEME = "theme"

    private val PROTOCOLS = mapOf(
        "wireguard" to Protocol.WIREGUARD,
        "openvpn" to Protocol.OPENVPN,
        "ikev2" to Protocol.IKEV2,
        "sslvpn" to Protocol.SSL_VPN,
    )
    private val THEMES = mapOf("system" to ThemeMode.SYSTEM, "light" to ThemeMode.LIGHT, "dark" to ThemeMode.DARK)

    fun parse(values: Map<String, Any?>): ParsedPolicy {
        val problems = mutableListOf<String>()

        fun string(key: String): String? = when (val value = values[key]) {
            null -> null
            is String -> value.trim().takeIf { it.isNotEmpty() }
            else -> null.also { problems += "$key must be a string" }
        }

        fun bool(key: String): Boolean? = when (val value = values[key]) {
            null -> null
            is Boolean -> value
            else -> null.also { problems += "$key must be true or false" }
        }

        val target = string(DEFAULT_CONNECT_TARGET)
        val defaultProfile = when {
            target == null -> null
            target.startsWith("profile:") && target.length > "profile:".length -> target.removePrefix("profile:")
            target.startsWith("group:") -> null.also { problems += "$DEFAULT_CONNECT_TARGET: failover groups are not supported yet" }
            else -> null.also { problems += "$DEFAULT_CONNECT_TARGET must be profile:<id> or group:<id>" }
        }
        val directory = string(PROVISIONING_DIRECTORY)?.takeIf {
            it.startsWith("/").also { absolute -> if (!absolute) problems += "$PROVISIONING_DIRECTORY must be an absolute path" }
        }
        // An empty selection would leave nothing to connect with: treat it as "no restriction".
        val protocols = when (val value = values[ALLOWED_PROTOCOLS]) {
            null -> null
            is Array<*> -> value.mapNotNull { key ->
                PROTOCOLS[key] ?: null.also { problems += "$ALLOWED_PROTOCOLS: unknown protocol '$key'" }
            }.toSet().takeIf { it.isNotEmpty() }
            else -> null.also { problems += "$ALLOWED_PROTOCOLS must be a list" }
        }
        // "user" is the declared default, so an MDM that sends every key does not lock the theme.
        val theme = string(THEME)?.takeIf { it != "user" }
            ?.let { THEMES[it] ?: null.also { _ -> problems += "$THEME: unknown value '$it'" } }

        val policy = ManagedPolicy(
            provisioningPayload = string(PROVISIONING_PAYLOAD),
            provisioningDirectory = directory,
            deleteAfterImport = bool(DELETE_AFTER_IMPORT),
            defaultProfileId = defaultProfile,
            autoConnectOnBoot = bool(AUTO_CONNECT_ON_BOOT) ?: false,
            allowUserProfiles = bool(ALLOW_USER_PROFILES) ?: true,
            allowProfileSwitch = bool(ALLOW_PROFILE_SWITCH) ?: true,
            allowUserDisconnect = bool(ALLOW_USER_DISCONNECT) ?: true,
            allowedProtocols = protocols,
            theme = theme,
        )
        return ParsedPolicy(policy, problems)
    }
}
