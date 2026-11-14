package com.example.pathfinder_vpn.core.model

import kotlinx.serialization.Serializable

/**
 * One firewall rule (design section 7.4), enforced by the packet filter. The first matching rule
 * decides; nothing matching means allow (or block, with [FilterPolicy.blockByDefault]). Admin rules (file, managed) come first and are locked.
 */
data class FirewallRule(
    val id: String,
    val enabled: Boolean = true,
    val action: Action,
    val direction: Direction = Direction.OUTBOUND,
    /** Null: any app. */
    val appPackage: String? = null,
    val protocol: L4 = L4.ANY,
    /** Null: anywhere. An IP address, a CIDR, or a host name (which also covers its subdomains). */
    val destination: String? = null,
    /** Null: any port. "443", "8000-8100" or a comma-separated list of both. */
    val ports: String? = null,
    /** Lower first. */
    val priority: Int = 100,
    val source: ProfileSource = ProfileSource.USER,
) {
    enum class Action { ALLOW, BLOCK }
    enum class Direction { OUTBOUND, INBOUND }
    enum class L4 { ANY, TCP, UDP, ICMP }

    val locked: Boolean get() = source != ProfileSource.USER

    /** Why the rule cannot be used, or null. */
    fun problem(): String? {
        if (id.isBlank()) return "the rule has no id"
        if (appPackage != null && !PACKAGE.matches(appPackage)) return "'$appPackage' is not a package name"
        if (destination != null && FirewallTarget.parse(destination) == null) return "'$destination' is not an IP address, CIDR or host name"
        if (ports != null) {
            if (protocol == L4.ICMP) return "ICMP has no ports"
            if (PortRanges.parse(ports) == null) return "'$ports' is not a port, a range like 8000-8100, or a list of them"
        }
        return null
    }

    private companion object {
        val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    }
}

/** A rule destination: an address range, or a host name and its subdomains. */
sealed interface FirewallTarget {
    data class Network(val address: ByteArray, val prefix: Int) : FirewallTarget {
        fun contains(ip: ByteArray): Boolean {
            if (ip.size != address.size) return false
            var bits = prefix
            for (i in address.indices) {
                if (bits <= 0) return true
                val mask = if (bits >= 8) 0xFF else (0xFF shl (8 - bits)) and 0xFF
                if ((ip[i].toInt() and mask) != (address[i].toInt() and mask)) return false
                bits -= 8
            }
            return true
        }

        override fun equals(other: Any?) = other is Network && prefix == other.prefix && address.contentEquals(other.address)
        override fun hashCode() = address.contentHashCode() * 31 + prefix
    }

    data class Host(val name: String) : FirewallTarget {
        fun matches(candidate: String) = Domains.coveredBy(candidate, name)
    }

    companion object {
        fun parse(text: String): FirewallTarget? {
            val value = text.trim().lowercase().removePrefix("*.")
            val address = value.substringBefore('/')
            val bytes = IpBytes.parse(address)
            if (bytes != null) {
                val prefix = if ('/' in value) value.substringAfter('/').toIntOrNull() ?: return null else bytes.size * 8
                if (prefix !in 0..bytes.size * 8) return null
                return Network(bytes, prefix)
            }
            return if (Domains.isName(value)) Host(value) else null
        }
    }
}

/** "443", "8000-8100", "80,443,8000-8100". */
object PortRanges {
    fun parse(text: String): List<IntRange>? {
        val parts = text.split(',').map { it.trim() }
        if (parts.any { it.isEmpty() }) return null
        return parts.map { part ->
            val low = part.substringBefore('-').toIntOrNull() ?: return null
            val high = if ('-' in part) part.substringAfter('-').toIntOrNull() ?: return null else low
            if (low !in 1..65535 || high !in low..65535) return null
            low..high
        }
    }
}

/** IPv4 and IPv6 literals to bytes, without DNS. */
object IpBytes {
    fun parse(text: String): ByteArray? {
        if (text.isEmpty()) return null
        return if (':' in text) v6(text) else v4(text)
    }

    private fun v4(text: String): ByteArray? {
        val parts = text.split('.')
        if (parts.size != 4) return null
        return ByteArray(4) { i ->
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || !part.all(Char::isDigit)) return null
            val value = part.toInt()
            if (value > 255) return null
            value.toByte()
        }
    }

    /** A string with ':' is parsed as an IPv6 literal, never looked up. */
    private fun v6(text: String): ByteArray? {
        if (text.count { it == ':' } < 2 || !text.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' || it == ':' || it == '.' }) return null
        return try {
            val address = java.net.InetAddress.getByName(text)
            // "::ffff:1.2.3.4" comes back as IPv4; keep the IPv6 form.
            if (address is java.net.Inet6Address) address.address else ByteArray(16).also {
                it[10] = -1; it[11] = -1; address.address.copyInto(it, 12)
            }
        } catch (_: java.net.UnknownHostException) {
            null
        }
    }
}

object Domains {
    private val LABEL = Regex("[a-z0-9_]([a-z0-9_-]{0,61}[a-z0-9_])?")

    fun normalize(name: String) = name.trim().trimEnd('.').lowercase()

    fun isName(name: String): Boolean {
        val labels = normalize(name).split('.')
        return labels.size in 1..127 && labels.all { LABEL.matches(it) } && labels.last().any(Char::isLetter)
    }

    /** True if [name] is [domain] or one of its subdomains. */
    fun coveredBy(name: String, domain: String): Boolean {
        val n = normalize(name)
        val d = normalize(domain)
        return n == d || n.endsWith(".$d")
    }
}

/**
 * Design section 7.3. Mode A uses a filtering resolver: plain addresses become the tun's DNS, an
 * https:// URL is reached over DoH by the packet filter. Mode B also blocks the domains of the
 * downloaded lists in the packet filter. The deny and allow lists apply in both modes.
 */
@Serializable
data class DnsFilterSettings(
    val enabled: Boolean = false,
    val mode: Mode = Mode.UPSTREAM_FILTERING_DNS,
    val upstream: List<String> = emptyList(),
    /** Hosts files or AdBlock-style domain lists. */
    val blocklistUrls: List<String> = emptyList(),
    val allowlist: List<String> = emptyList(),
    val denylist: List<String> = emptyList(),
    /** Also block well-known DNS-over-HTTPS servers, so apps can't resolve around the filter. */
    val blockDoh: Boolean = false,
) {
    enum class Mode { UPSTREAM_FILTERING_DNS, LOCAL_BLOCKLIST }
}

/** dns_filter_mode: forces the DNS filter on (in a mode) or off. */
enum class DnsFilterMode { OFF, UPSTREAM, LOCAL }

/** What the packet filter and the tun DNS enforce for a session. */
data class FilterPolicy(
    /** Enabled rules in evaluation order. */
    val rules: List<FirewallRule> = emptyList(),
    /** Block the domains of the downloaded lists (Mode B). */
    val blockLists: Boolean = false,
    val blocklistUrls: List<String> = emptyList(),
    val allowlist: List<String> = emptyList(),
    val denylist: List<String> = emptyList(),
    /** Forward DNS queries here over DoH. */
    val dohUrl: String? = null,
    /** Replace the tun's DNS servers (Mode A with plain addresses). */
    val dnsServers: List<String> = emptyList(),
    /** Answer lookups of well-known DoH servers as blocked (the configured [dohUrl] excepted). */
    val blockDoh: Boolean = false,
    /** Block what no rule matches (this app's own connections and lookups to the tun's DNS excepted). */
    val blockByDefault: Boolean = false,
) {
    /** Nothing to do per packet: the engine can have the tun itself. */
    val usesPacketFilter: Boolean get() = rules.isNotEmpty() || blockByDefault || blockLists || denylist.isNotEmpty() || dohUrl != null || blockDoh
}

fun effectiveDnsFilter(user: DnsFilterSettings, policy: ManagedPolicy): DnsFilterSettings {
    val managed = user.copy(
        upstream = policy.dnsFilterUpstream.ifEmpty { user.upstream },
        blocklistUrls = policy.dnsBlocklistUrls.ifEmpty { user.blocklistUrls },
        blockDoh = policy.dnsBlockDoh ?: user.blockDoh,
    )
    return when (policy.dnsFilterMode) {
        null -> managed
        DnsFilterMode.OFF -> managed.copy(enabled = false)
        DnsFilterMode.UPSTREAM -> managed.copy(enabled = true, mode = DnsFilterSettings.Mode.UPSTREAM_FILTERING_DNS)
        DnsFilterMode.LOCAL -> managed.copy(enabled = true, mode = DnsFilterSettings.Mode.LOCAL_BLOCKLIST)
    }
}

/** Managed rules first, then the provisioning file's, then the user's; by priority within each. */
fun effectiveRules(stored: List<FirewallRule>, managed: List<FirewallRule>): List<FirewallRule> {
    val order = listOf(ProfileSource.MANAGED_CONFIG, ProfileSource.FILE_IMPORT, ProfileSource.USER)
    return (managed + stored)
        .filter { it.enabled && it.problem() == null }
        .sortedWith(compareBy<FirewallRule> { order.indexOf(it.source) }.thenBy { it.priority })
}

fun filterPolicy(dns: DnsFilterSettings, rules: List<FirewallRule>, blockByDefault: Boolean = false): FilterPolicy {
    if (!dns.enabled) return FilterPolicy(rules = rules, blockByDefault = blockByDefault)
    val (urls, addresses) = dns.upstream.map(String::trim).filter(String::isNotEmpty).partition { it.startsWith("https://") }
    val local = dns.mode == DnsFilterSettings.Mode.LOCAL_BLOCKLIST
    return FilterPolicy(
        rules = rules,
        blockLists = local && dns.blocklistUrls.isNotEmpty(),
        blocklistUrls = if (local) dns.blocklistUrls else emptyList(),
        allowlist = dns.allowlist.map(Domains::normalize),
        denylist = dns.denylist.map(Domains::normalize),
        dohUrl = urls.firstOrNull(),
        dnsServers = addresses.filter { IpBytes.parse(it) != null },
        blockDoh = dns.blockDoh,
        blockByDefault = blockByDefault,
    )
}
