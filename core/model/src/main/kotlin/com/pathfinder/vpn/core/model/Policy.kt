package com.pathfinder.vpn.core.model


enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Launcher icon and label, one activity-alias each (design 10.2); anything but [DEFAULT] is discreet. */
enum class AppIcon(val label: String) {
    DEFAULT("Pathfinder VPN"),
    CALCULATOR("Calculator"),
    NOTES("Notes"),
    WEATHER("Weather"),
    PLAIN("Utilities"),
}

/** What the app lock (the device screen lock: fingerprint, face, PIN, pattern or password) protects. */
enum class AppLockMode {
    OFF,
    /** Settings, imports, profile and group changes, sign-in details; connecting and switching stay free. */
    CHANGES,
    /** The whole app. */
    OPEN,
}

/** User-facing global settings (DataStore). The managed policy overrides some of them. */
data class AppSettings(
    /** Dark is the brand's main look (icon&style guide); there is no dynamic color, so the brand stays. */
    val theme: ThemeMode = ThemeMode.DARK,
    val appIcon: AppIcon = AppIcon.DEFAULT,
    /** No launcher entry at all; the app opens from its App info page (Android Settings → Apps). */
    val hideLauncherIcon: Boolean = false,
    /** The notification's only text while a discreet icon is in use. */
    val discreetNotificationText: String = DEFAULT_DISCREET_TEXT,
    /** What Home, the QS tile and always-on connect to; null = the first profile. */
    val defaultTarget: ConnectTarget? = null,
    /** Block traffic while reconnecting or failing over (design section 7.1). */
    val killSwitch: Boolean = false,
    /** With the kill switch: stay blocked after a final failure until the user disconnects. */
    val blockOnStop: Boolean = false,
    /** Never give up after a failure: try the default target again every few seconds until the user disconnects. */
    val alwaysReconnect: Boolean = false,
    /** The managed kill_switch value last pushed into [killSwitch], so it is pushed once. */
    val appliedManagedKillSwitch: String? = null,
    /** Provisioning files hold clear-text keys: delete after import, or move to processed/. */
    val deleteImportedFiles: Boolean = true,
    /** SAF tree for the provisioning folder, used when all files access is not granted. */
    val provisioningTreeUri: String? = null,
    /** The managed default_connect_target last pushed into [defaultTarget], so it is pushed once. */
    val appliedManagedDefault: String? = null,
    /** Ad blocking (design section 7.3); a provisioning file's dnsFilter replaces it. */
    val dnsFilter: DnsFilterSettings = DnsFilterSettings(),
    /** Firewall: block what no rule allows; a provisioning file's firewallDefault sets it. */
    val firewallBlockByDefault: Boolean = false,
    val appLock: AppLockMode = AppLockMode.OFF,
    /** Connect or disconnect by network (Settings → Automatic connection). */
    val networkRules: NetworkRules = NetworkRules(),
    /**
     * Check which packet sizes get through each connection and lower the TCP segment size (MSS)
     * when big packets are lost. Puts the packet filter in place even without filtering.
     */
    val adjustPacketSize: Boolean = true,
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
