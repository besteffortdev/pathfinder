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

data class KillSwitchSettings(
    val enabled: Boolean,                   // keep traffic blocked during reconnect/failover and on failure
    val blockOnStop: Boolean = false,       // stay blocked after a failure until user disconnects
)

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** User-facing global settings (DataStore). Managed policy overrides arrive in Phase 3. */
data class AppSettings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    /** What Home, the QS tile and always-on connect to; null = the first profile. */
    val defaultProfileId: String? = null,
)
