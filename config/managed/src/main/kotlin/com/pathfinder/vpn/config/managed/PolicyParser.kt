/*
 * Managed configuration bundle -> ManagedPolicy. Keys match app/src/main/res/xml/app_restrictions.xml.
 *
 * A key the MDM did not set is absent, so it keeps the unmanaged default. A bad value is ignored
 * and reported, never fatal. Choice keys default to "user", which means "not managed", so an MDM
 * that sends every key with its default locks nothing.
 */
package com.pathfinder.vpn.config.managed

import com.pathfinder.vpn.config.format.FilterParsing
import com.pathfinder.vpn.config.format.ProvisioningKeys
import com.pathfinder.vpn.config.format.ProvisioningSignature
import com.pathfinder.vpn.core.model.AppIcon
import com.pathfinder.vpn.core.model.AppLockMode
import com.pathfinder.vpn.core.model.DnsFilterMode
import com.pathfinder.vpn.core.model.IpBytes
import com.pathfinder.vpn.core.model.KillSwitchMode
import com.pathfinder.vpn.core.model.ManagedPolicy
import com.pathfinder.vpn.core.model.ProfileSource
import com.pathfinder.vpn.core.model.Protocol
import com.pathfinder.vpn.core.model.SplitTunnel
import com.pathfinder.vpn.core.model.ThemeMode
import com.pathfinder.vpn.tunnel.api.RouteCalculator

data class ParsedPolicy(val policy: ManagedPolicy, val problems: List<String> = emptyList())

/** Managed configuration bundle -> policy, keys as in app_restrictions.xml (rules in the file header). */
object PolicyParser {
    const val PROVISIONING_PAYLOAD = "provisioning_payload"
    const val PROVISIONING_DIRECTORY = "provisioning_directory"
    const val PROVISIONING_SIGNING_KEY = "provisioning_signing_key"
    const val PROVISIONING_DECRYPTION_KEY = "provisioning_decryption_key"
    const val PROVISIONING_REQUIRE_ENCRYPTION = "provisioning_require_encryption"
    const val DELETE_AFTER_IMPORT = "delete_after_import"
    const val DEFAULT_CONNECT_TARGET = "default_connect_target"
    const val AUTO_CONNECT_ON_BOOT = "auto_connect_on_boot"
    const val ALLOW_USER_PROFILES = "allow_user_profiles"
    const val ALLOW_PROFILE_SWITCH = "allow_profile_switch"
    const val ALLOW_USER_DISCONNECT = "allow_user_disconnect"
    const val ALLOWED_PROTOCOLS = "allowed_protocols"
    const val THEME = "theme"
    const val KILL_SWITCH = "kill_switch"
    const val BLOCK_ON_STOP = "block_on_stop"
    const val ALWAYS_RECONNECT = "always_reconnect"
    const val HIDE_LAUNCHER_ICON = "hide_launcher_icon"
    const val APP_LOCK = "app_lock"
    const val SPLIT_TUNNEL_APP_MODE = "split_tunnel_app_mode"
    const val SPLIT_TUNNEL_PACKAGES = "split_tunnel_packages"
    const val EXCLUDED_ROUTES = "excluded_routes"
    const val ALLOW_LAN = "allow_lan"
    const val HEALTH_CHECK_URL = "health_check_url"
    const val FAILOVER_CONNECT_TIMEOUT_SEC = "failover_connect_timeout_sec"
    const val APP_ICON = "app_icon"
    const val DNS_FILTER_MODE = "dns_filter_mode"
    const val DNS_FILTER_UPSTREAM = "dns_filter_upstream"
    const val DNS_BLOCKLIST_URLS = "dns_blocklist_urls"
    const val DNS_BLOCK_DOH = "dns_block_doh"
    const val FIREWALL_RULES = "firewall_rules"
    const val FIREWALL_DEFAULT = "firewall_default"
    const val AUTO_CONNECT_UNTRUSTED_WIFI = "auto_connect_untrusted_wifi"
    const val AUTO_CONNECT_MOBILE_DATA = "auto_connect_mobile_data"
    const val DISCONNECT_ON_TRUSTED_WIFI = "disconnect_on_trusted_wifi"
    const val TRUSTED_WIFI_SSIDS = "trusted_wifi_ssids"
    private val DNS_MODES = mapOf("off" to DnsFilterMode.OFF, "upstream" to DnsFilterMode.UPSTREAM, "local" to DnsFilterMode.LOCAL)

    private const val USER = "user"
    private val PROTOCOLS = mapOf(
        "wireguard" to Protocol.WIREGUARD,
        "openvpn" to Protocol.OPENVPN,
        "ikev2" to Protocol.IKEV2,
        "sslvpn" to Protocol.SSL_VPN,
        "netbird" to Protocol.NETBIRD,
        "tailscale" to Protocol.TAILSCALE,
        "zerotier" to Protocol.ZEROTIER,
    )
    private val THEMES = mapOf("system" to ThemeMode.SYSTEM, "light" to ThemeMode.LIGHT, "dark" to ThemeMode.DARK)
    private val ICONS = AppIcon.entries.associateBy { it.name.lowercase() }
    private val ON_OFF = mapOf("on" to true, "off" to false)
    private val VISIBILITY = mapOf("hide" to true, "show" to false)
    private val FIREWALL_DEFAULTS = mapOf("block" to true, "allow" to false)
    private val APP_LOCKS = mapOf("off" to AppLockMode.OFF, "changes" to AppLockMode.CHANGES, "open" to AppLockMode.OPEN)
    private val KILL_SWITCHES = mapOf("off" to KillSwitchMode.OFF, "on" to KillSwitchMode.ON, "on_locked" to KillSwitchMode.ON_LOCKED)
    private val APP_MODES = mapOf(
        "all" to SplitTunnel.AppMode.ALL,
        "include_only" to SplitTunnel.AppMode.INCLUDE_ONLY,
        "exclude" to SplitTunnel.AppMode.EXCLUDE,
    )
    private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    private val SEPARATORS = Regex("[\\s,;]+")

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

        fun <T> choice(key: String, choices: Map<String, T>): T? = string(key)?.takeIf { it != USER }
            ?.let { choices[it] ?: null.also { _ -> problems += "$key: unknown value '$it'" } }

        /** A list typed into one text field: commas, semicolons, spaces or new lines between items. */
        fun list(key: String, valid: (String) -> Boolean, what: String): List<String> =
            string(key)?.split(SEPARATORS)?.filter { it.isNotEmpty() }
                ?.filter { valid(it).also { ok -> if (!ok) problems += "$key: '$it' is not $what" } }
                .orEmpty()

        // An id or a name, resolved against the profiles and groups when it is used.
        val target = string(DEFAULT_CONNECT_TARGET)
        val directory = string(PROVISIONING_DIRECTORY)?.takeIf {
            it.startsWith("/").also { absolute -> if (!absolute) problems += "$PROVISIONING_DIRECTORY must be an absolute path" }
        }
        // Kept even when unreadable: the folder then refuses every file rather than trusting all.
        val signingKey = string(PROVISIONING_SIGNING_KEY)?.also {
            if (ProvisioningSignature.publicKey(it) == null) problems += "$PROVISIONING_SIGNING_KEY is not a PEM public key (EC, RSA or Ed25519)"
        }
        // Kept even when unreadable: encrypted files then fail with this reason instead of "no key".
        val decryptionKey = string(PROVISIONING_DECRYPTION_KEY)?.also {
            if (ProvisioningKeys.privateKeys(it) == null) problems += "$PROVISIONING_DECRYPTION_KEY is not one or more PEM X25519 private keys"
        }
        // An empty selection would leave nothing to connect with: treat it as "no restriction".
        val protocols = when (val value = values[ALLOWED_PROTOCOLS]) {
            null -> null
            is Array<*> -> value.mapNotNull { key ->
                PROTOCOLS[key] ?: null.also { problems += "$ALLOWED_PROTOCOLS: unknown protocol '$key'" }
            }.toSet().takeIf { it.isNotEmpty() }
            else -> null.also { problems += "$ALLOWED_PROTOCOLS must be a list" }
        }
        val healthUrl = string(HEALTH_CHECK_URL)?.takeIf {
            (it.startsWith("https://") || it.startsWith("http://"))
                .also { ok -> if (!ok) problems += "$HEALTH_CHECK_URL must be an http:// or https:// URL" }
        }
        val timeout = when (val value = values[FAILOVER_CONNECT_TIMEOUT_SEC]) {
            null -> null
            0 -> null // the declared default: keep each group's own
            is Int -> value.takeIf { it in 1..300 } ?: null.also { problems += "$FAILOVER_CONNECT_TIMEOUT_SEC must be from 1 to 300" }
            else -> null.also { problems += "$FAILOVER_CONNECT_TIMEOUT_SEC must be a number" }
        }

        val policy = ManagedPolicy(
            provisioningPayload = string(PROVISIONING_PAYLOAD),
            provisioningDirectory = directory,
            provisioningSigningKey = signingKey,
            provisioningDecryptionKey = decryptionKey,
            requireEncryptedFiles = bool(PROVISIONING_REQUIRE_ENCRYPTION) ?: false,
            deleteAfterImport = bool(DELETE_AFTER_IMPORT),
            defaultTargetRef = target,
            autoConnectOnBoot = bool(AUTO_CONNECT_ON_BOOT) ?: false,
            allowUserProfiles = bool(ALLOW_USER_PROFILES) ?: true,
            allowProfileSwitch = bool(ALLOW_PROFILE_SWITCH) ?: true,
            allowUserDisconnect = bool(ALLOW_USER_DISCONNECT) ?: true,
            allowedProtocols = protocols,
            theme = choice(THEME, THEMES),
            killSwitch = choice(KILL_SWITCH, KILL_SWITCHES),
            blockOnStop = choice(BLOCK_ON_STOP, ON_OFF),
            alwaysReconnect = choice(ALWAYS_RECONNECT, ON_OFF),
            splitTunnelAppMode = choice(SPLIT_TUNNEL_APP_MODE, APP_MODES),
            splitTunnelPackages = list(SPLIT_TUNNEL_PACKAGES, PACKAGE::matches, "a package name"),
            excludedRoutes = list(EXCLUDED_ROUTES, RouteCalculator::isCidr, "a CIDR route"),
            allowLan = bool(ALLOW_LAN) ?: false,
            healthCheckUrl = healthUrl,
            failoverConnectTimeoutSec = timeout,
            appIcon = choice(APP_ICON, ICONS),
            hideLauncherIcon = choice(HIDE_LAUNCHER_ICON, VISIBILITY),
            appLock = choice(APP_LOCK, APP_LOCKS),
            dnsFilterMode = choice(DNS_FILTER_MODE, DNS_MODES),
            dnsFilterUpstream = list(DNS_FILTER_UPSTREAM, { FilterParsing.isHttpsUrl(it) || IpBytes.parse(it) != null }, "an IP address or https:// URL"),
            dnsBlocklistUrls = list(DNS_BLOCKLIST_URLS, FilterParsing::isHttpsUrl, "an https:// URL"),
            dnsBlockDoh = choice(DNS_BLOCK_DOH, ON_OFF),
            autoConnectUntrustedWifi = choice(AUTO_CONNECT_UNTRUSTED_WIFI, ON_OFF),
            autoConnectMobileData = choice(AUTO_CONNECT_MOBILE_DATA, ON_OFF),
            disconnectOnTrustedWifi = choice(DISCONNECT_ON_TRUSTED_WIFI, ON_OFF),
            // Names may contain spaces: only commas and new lines separate them.
            trustedWifiSsids = string(TRUSTED_WIFI_SSIDS)?.split(',', '\n')?.map { it.trim() }?.filter { it.isNotEmpty() }
                ?.filter { (it.toByteArray().size <= 32).also { ok -> if (!ok) problems += "$TRUSTED_WIFI_SSIDS: '$it' is longer than 32 bytes" } }
                ?.takeIf { it.isNotEmpty() },
            firewallBlockByDefault = choice(FIREWALL_DEFAULT, FIREWALL_DEFAULTS),
            firewallRules = string(FIREWALL_RULES)?.let { text ->
                FilterParsing.parseRules(text, ProfileSource.MANAGED_CONFIG).also { problems += it.errors.map { e -> "$FIREWALL_RULES: $e" } }.rules
            }.orEmpty(),
        )
        return ParsedPolicy(policy, problems)
    }
}
