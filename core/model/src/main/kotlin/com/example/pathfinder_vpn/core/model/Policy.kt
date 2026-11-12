package com.example.pathfinder_vpn.core.model

data class FirewallRule(
    val id: String,
    val enabled: Boolean,
    val action: Action,
    val direction: Direction = Direction.OUTBOUND,
    val appPackage: String? = null,         // null = any app
    val protocol: L4 = L4.ANY,
    val destination: String? = null,        // CIDR or hostname
    val ports: String? = null,              // "443", "8000-8100"
    val priority: Int,
    val source: ProfileSource,
) {
    enum class Action { ALLOW, BLOCK }
    enum class Direction { OUTBOUND, INBOUND }
    enum class L4 { ANY, TCP, UDP, ICMP }
}

data class DnsFilterSettings(
    val enabled: Boolean,
    val mode: Mode,
    val upstream: List<String>,             // e.g. AdGuard DNS, NextDNS, Pi-hole/AdGuard Home; DoH URLs allowed
    val blocklistUrls: List<String>,        // hosts / AdBlock-style lists (LOCAL_BLOCKLIST mode)
    val allowlist: List<String>,
    val denylist: List<String>,
) {
    enum class Mode { UPSTREAM_FILTERING_DNS, LOCAL_BLOCKLIST }
}

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/**
 * Launcher icon and label (design section 10.2): one activity-alias each in app/, only one enabled.
 * Anything but [DEFAULT] is discreet: the notification then hides that this is a VPN.
 */
enum class AppIcon(val label: String) {
    DEFAULT("Pathfinder VPN"),
    CALCULATOR("Calculator"),
    NOTES("Notes"),
    WEATHER("Weather"),
    PLAIN("Utilities"),
}

/** User-facing global settings (DataStore). The managed policy overrides some of them. */
data class AppSettings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val appIcon: AppIcon = AppIcon.DEFAULT,
    /** The notification's only text while a discreet icon is in use. */
    val discreetNotificationText: String = DEFAULT_DISCREET_TEXT,
    /** What Home, the QS tile and always-on connect to; null = the first profile. */
    val defaultTarget: ConnectTarget? = null,
    /** Block traffic while reconnecting or failing over (design section 7.1). */
    val killSwitch: Boolean = false,
    /** With the kill switch: stay blocked after a final failure until the user disconnects. */
    val blockOnStop: Boolean = false,
    /** The managed kill_switch value last pushed into [killSwitch], so it is pushed once. */
    val appliedManagedKillSwitch: String? = null,
    /** Provisioning files hold clear-text keys: delete after import, or move to processed/. */
    val deleteImportedFiles: Boolean = true,
    /** SAF tree for the provisioning folder, used when all files access is not granted. */
    val provisioningTreeUri: String? = null,
    /** The managed default_connect_target last pushed into [defaultTarget], so it is pushed once. */
    val appliedManagedDefault: String? = null,
) {
    companion object {
        const val DEFAULT_DISCREET_TEXT = "Running"
    }
}

enum class ImportStatus { SUCCESS, PARTIAL, FAILED, DUPLICATE }

/** One processed provisioning file, for the import history screen. */
data class ImportRecord(
    val id: Long = 0,
    val fileName: String,
    val source: ProfileSource = ProfileSource.FILE_IMPORT,
    val sha256: String,
    val importedAt: java.time.Instant,
    val status: ImportStatus,
    val profilesImported: Int = 0,
    val profilesUnchanged: Int = 0,
    val profilesRemoved: Int = 0,
    val groupsChanged: Int = 0,
    val groupsRemoved: Int = 0,
    val errors: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
)
