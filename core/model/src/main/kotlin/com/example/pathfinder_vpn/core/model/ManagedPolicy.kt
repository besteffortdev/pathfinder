package com.example.pathfinder_vpn.core.model

/** kill_switch: OFF and ON set the user's switch once; ON_LOCKED keeps it on. */
enum class KillSwitchMode { OFF, ON, ON_LOCKED }

/**
 * What the MDM set through managed configurations (design section 9.1). Every field defaults to
 * "not managed", so an unmanaged device behaves exactly as before.
 * Precedence everywhere: managed config > imported file > user setting.
 */
data class ManagedPolicy(
    /** A full provisioning file, imported as the desired state of the managed profiles. */
    val provisioningPayload: String? = null,
    val provisioningDirectory: String? = null,
    /** PEM public key: folder files apply only with a matching detached signature. */
    val provisioningSigningKey: String? = null,
    /** PEM X25519 private keys: files encrypted for one of them open without a password. */
    val provisioningDecryptionKey: String? = null,
    /** Folder files and picked files must be encrypted (organization key or password). */
    val requireEncryptedFiles: Boolean = false,
    val deleteAfterImport: Boolean? = null,
    /** default_connect_target as written: an id or a name, optionally after "profile:" or "group:" ([resolveTarget]). */
    val defaultTargetRef: String? = null,
    val autoConnectOnBoot: Boolean = false,
    val allowUserProfiles: Boolean = true,
    val allowProfileSwitch: Boolean = true,
    val allowUserDisconnect: Boolean = true,
    /** Null means every protocol. */
    val allowedProtocols: Set<Protocol>? = null,
    val theme: ThemeMode? = null,
    val killSwitch: KillSwitchMode? = null,
    /** block_on_stop: forces "stay blocked until you disconnect" (it acts only with the kill switch on). Null: the user's switch. */
    val blockOnStop: Boolean? = null,
    /** When set, replaces every profile's per-app split tunnel. */
    val splitTunnelAppMode: SplitTunnel.AppMode? = null,
    val splitTunnelPackages: List<String> = emptyList(),
    /** Added to every profile's excluded routes. */
    val excludedRoutes: List<String> = emptyList(),
    /** True forces LAN access for every profile; false leaves it to the profile. */
    val allowLan: Boolean = false,
    /** Replaces every health check with an HTTP probe of this URL. */
    val healthCheckUrl: String? = null,
    val failoverConnectTimeoutSec: Int? = null,
    /** Forces the launcher icon; the user cannot change it. */
    val appIcon: AppIcon? = null,
    /** hide_launcher_icon: true hides every launcher entry, false always shows one. Null: the user's switch. */
    val hideLauncherIcon: Boolean? = null,
    /** app_lock: forces the app lock (Settings → App lock). Null: the user's choice. */
    val appLock: AppLockMode? = null,
    /** Null: the user's DNS filter. */
    val dnsFilterMode: DnsFilterMode? = null,
    /** Replace the user's lists when not empty. */
    val dnsFilterUpstream: List<String> = emptyList(),
    val dnsBlocklistUrls: List<String> = emptyList(),
    /** dns_block_doh: forces "block DNS-over-HTTPS servers" on or off. Null: the user's switch. */
    val dnsBlockDoh: Boolean? = null,
    /** auto_connect_untrusted_wifi, auto_connect_mobile_data, disconnect_on_trusted_wifi: null leaves each to the user. */
    val autoConnectUntrustedWifi: Boolean? = null,
    val autoConnectMobileData: Boolean? = null,
    val disconnectOnTrustedWifi: Boolean? = null,
    /** trusted_wifi_ssids: replaces the user's trusted networks when set. */
    val trustedWifiSsids: List<String>? = null,
    /** firewall_default: block or allow what no rule matches. Null: the user's switch. */
    val firewallBlockByDefault: Boolean? = null,
    /** Locked, evaluated before every other rule. */
    val firewallRules: List<FirewallRule> = emptyList(),
) {
    val isManaged: Boolean get() = this != ManagedPolicy()

    fun allows(protocol: Protocol) = allowedProtocols?.contains(protocol) ?: true
}

/** The kill switch in effect: the user's switch unless the MDM locked it on. */
fun effectiveKillSwitch(settings: AppSettings, policy: ManagedPolicy) =
    policy.killSwitch == KillSwitchMode.ON_LOCKED || settings.killSwitch

fun effectiveAppIcon(settings: AppSettings, policy: ManagedPolicy) = policy.appIcon ?: settings.appIcon

fun effectiveBlockOnStop(settings: AppSettings, policy: ManagedPolicy) = policy.blockOnStop ?: settings.blockOnStop

fun effectiveFirewallBlockByDefault(settings: AppSettings, policy: ManagedPolicy) =
    policy.firewallBlockByDefault ?: settings.firewallBlockByDefault

/**
 * Whether the launcher entries are hidden. hide_launcher_icon decides when set; otherwise the
 * user's switch, which an icon set by the organization (app_icon) overrides.
 */
fun effectiveHideLauncherIcon(settings: AppSettings, policy: ManagedPolicy) =
    policy.hideLauncherIcon ?: (settings.hideLauncherIcon && policy.appIcon == null)

/** The launcher entry, or null when hidden. */
fun effectiveLauncherIcon(settings: AppSettings, policy: ManagedPolicy): AppIcon? =
    if (effectiveHideLauncherIcon(settings, policy)) null else effectiveAppIcon(settings, policy)

/**
 * What Home shows as selected and what always-on and the QS tile connect to.
 * [chosen] is the last choice stored on the device (by the user or an imported file).
 * A group is usable while at least one of its profiles is.
 */
fun effectiveDefaultTarget(
    profiles: List<Profile>,
    groups: List<FailoverGroup>,
    chosen: ConnectTarget?,
    policy: ManagedPolicy,
): ConnectTarget? {
    val usable = profiles.filter { it.enabled && policy.allows(it.protocol) }.mapTo(HashSet()) { it.id }
    fun valid(target: ConnectTarget?) = target?.takeIf {
        when (it) {
            is ConnectTarget.Single -> it.profileId in usable
            is ConnectTarget.Group -> groups.any { group -> group.id == it.groupId && group.profileIds.any(usable::contains) }
        }
    }
    val managed = valid(policy.defaultTargetRef?.let { resolveTarget(it, profiles, groups) })
    return (if (policy.allowProfileSwitch) null else managed)
        ?: valid(chosen)
        ?: managed
        ?: profiles.firstOrNull { it.id in usable }?.let { ConnectTarget.Single(it.id) }
}

/** The app lock in effect: app_lock when set, otherwise the user's choice. */
fun effectiveAppLock(settings: AppSettings, policy: ManagedPolicy) = policy.appLock ?: settings.appLock
