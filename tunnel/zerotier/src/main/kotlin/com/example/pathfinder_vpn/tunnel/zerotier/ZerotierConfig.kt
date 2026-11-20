package com.example.pathfinder_vpn.tunnel.zerotier

import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.tunnel.api.TunConfig
import java.net.InetAddress

/** An address with a prefix length ("10.147.17.5/24"); [bytes] is 4 or 16 long. */
internal data class IpPrefix(val bytes: ByteArray, val bits: Int) {
    val v6 get() = bytes.size == 16

    /** The network itself: host bits cleared. */
    val network: IpPrefix
        get() = IpPrefix(ByteArray(bytes.size) { i -> (bytes[i].toInt() and mask(i)).toByte() }, bits)

    fun contains(address: ByteArray): Boolean =
        address.size == bytes.size && bytes.indices.all { (bytes[it].toInt() xor address[it].toInt()) and mask(it) == 0 }

    /** The directed broadcast address (IPv4). */
    val broadcast: ByteArray get() = ByteArray(bytes.size) { i -> (bytes[i].toInt() or mask(i).inv()).toByte() }

    /** The address ([address]) without the prefix length. */
    val address: String get() = InetAddress.getByAddress(bytes).hostAddress!!.substringBefore('%')

    val isDefault get() = bits == 0

    /**
     * Public IP space (not private, shared, link-local, loopback or multicast), as ZeroTier's
     * `allowGlobal` means it.
     */
    val isGlobal: Boolean
        get() {
            val b = bytes.map { it.toInt() and 0xff }
            return if (!v6) {
                !(b[0] == 10 || b[0] == 127 || b[0] == 0 || b[0] >= 224 ||
                    (b[0] == 172 && b[1] in 16..31) || (b[0] == 192 && b[1] == 168) ||
                    (b[0] == 169 && b[1] == 254) || (b[0] == 100 && b[1] in 64..127))
            } else {
                // fc00::/7 unique local (ZeroTier's RFC4193 and 6PLANE), fe80::/10, ff00::/8, ::/8.
                !((b[0] and 0xfe) == 0xfc || (b[0] == 0xfe && (b[1] and 0xc0) == 0x80) || b[0] == 0xff || b[0] == 0)
            }
        }

    private fun mask(i: Int): Int {
        val left = bits - i * 8
        return when {
            left >= 8 -> 0xff
            left <= 0 -> 0
            else -> (0xff shl (8 - left)) and 0xff
        }
    }

    override fun toString() = "$address/$bits"
    override fun equals(other: Any?) = other is IpPrefix && bits == other.bits && bytes.contentEquals(other.bytes)
    override fun hashCode() = bytes.contentHashCode() * 31 + bits

    companion object {
        /** "a.b.c.d/n" or "x::y/n" (literals only: never a DNS lookup); null otherwise. */
        fun parse(text: String): IpPrefix? {
            val address = text.substringBefore('/').trim()
            val bits = text.substringAfter('/', "").trim().toIntOrNull()
            val bytes = literal(address) ?: return null
            val max = bytes.size * 8
            return IpPrefix(bytes, bits ?: max).takeIf { it.bits in 0..max }
        }

        fun literal(text: String): ByteArray? {
            if (text.isEmpty() || !(text.all { it.isDigit() || it == '.' } || ':' in text)) return null
            if (':' in text && !text.all { it.isLetterOrDigit() || it == ':' || it == '.' }) return null
            return runCatching { InetAddress.getByName(text).address }.getOrNull()
        }
    }
}

/** A network configuration from the core (zerotier_jni.cpp `configText`). */
internal data class NetworkConfig(
    val networkId: Long,
    val mac: Long,
    val name: String,
    val status: Int,
    val mtu: Int,
    val broadcast: Boolean,
    val addresses: List<IpPrefix>,
    val routes: List<Route>,
    val dnsDomain: String?,
    val dnsServers: List<String>,
    val sso: Boolean,
    val authUrl: String?,
) {
    data class Route(val target: IpPrefix, val via: ByteArray?, val flags: Int) {
        override fun equals(other: Any?) =
            other is Route && target == other.target && flags == other.flags && via.contentEquals(other.via)
        override fun hashCode() = target.hashCode() * 31 + (via?.contentHashCode() ?: 0)
    }

    companion object {
        const val STATUS_REQUESTING = 0
        const val STATUS_OK = 1
        const val STATUS_ACCESS_DENIED = 2
        const val STATUS_NOT_FOUND = 3
        const val STATUS_PORT_ERROR = 4
        const val STATUS_CLIENT_TOO_OLD = 5
        const val STATUS_AUTHENTICATION_REQUIRED = 6
    }
}

/** What the tun and the Ethernet emulation need from a network configuration. Pure. */
internal object ZerotierConfig {
    const val DEFAULT_MTU = 2800

    fun parse(text: String): NetworkConfig {
        val values = text.lineSequence().filter { '=' in it }.map { it.substringBefore('=') to it.substringAfter('=') }.toList()
        fun one(key: String) = values.firstOrNull { it.first == key }?.second
        fun all(key: String) = values.filter { it.first == key }.map { it.second }
        return NetworkConfig(
            networkId = one("nwid")?.let { java.lang.Long.parseUnsignedLong(it, 16) } ?: 0,
            mac = one("mac")?.toLongOrNull(16) ?: 0,
            name = one("name").orEmpty(),
            status = one("status")?.toIntOrNull() ?: NetworkConfig.STATUS_REQUESTING,
            mtu = one("mtu")?.toIntOrNull() ?: DEFAULT_MTU,
            broadcast = one("broadcast") == "1",
            addresses = all("addr").mapNotNull(IpPrefix::parse),
            routes = all("route").mapNotNull { line ->
                val parts = line.split(',')
                val target = IpPrefix.parse(parts[0]) ?: return@mapNotNull null
                NetworkConfig.Route(target, parts.getOrNull(1)?.takeIf { it.isNotBlank() }?.let(IpPrefix::literal), parts.getOrNull(2)?.toIntOrNull() ?: 0)
            },
            dnsDomain = one("dns.domain")?.trim()?.ifEmpty { null },
            dnsServers = all("dns.server").filter { IpPrefix.literal(it) != null },
            sso = one("sso") == "1",
            authUrl = one("authUrl")?.trim()?.ifEmpty { null },
        )
    }

    /** The addresses this device may use: ZeroTier's allowManaged, then allowGlobal. */
    fun addresses(config: NetworkConfig, settings: ProtocolSettings.Zerotier): List<IpPrefix> =
        config.addresses.filter { settings.allowGlobal || !it.isGlobal }

    /** The pushed routes this device accepts: a default route needs allowDefault, public space allowGlobal. */
    fun routes(config: NetworkConfig, settings: ProtocolSettings.Zerotier): List<NetworkConfig.Route> {
        val own = config.addresses.map { it.bytes }
        return config.routes.filter { route ->
            when {
                // A route through this device itself (it is the gateway of that route).
                route.via != null && own.any { it.contentEquals(route.via) } -> false
                route.target.isDefault -> settings.allowDefault
                route.target.isGlobal -> settings.allowGlobal
                else -> true
            }
        }
    }

    fun tun(sessionName: String, config: NetworkConfig, settings: ProtocolSettings.Zerotier): TunConfig {
        val addresses = addresses(config, settings)
        val routes = (addresses.map { it.network } + routes(config, settings).map { it.target.network }).map(IpPrefix::toString).distinct()
        val dns = config.dnsServers.takeIf { settings.allowDns }.orEmpty()
        return TunConfig(
            sessionName = sessionName,
            addresses = addresses.map(IpPrefix::toString),
            routes = routes,
            dnsServers = dns,
            searchDomains = listOfNotNull(config.dnsDomain).takeIf { dns.isNotEmpty() }.orEmpty(),
            mtu = config.mtu.takeIf { it in 1280..10000 } ?: DEFAULT_MTU,
            // Only the network and its routes go through ZeroTier, as in ZeroTier's own app.
            allowUnroutedFamilies = true,
        )
    }

    /** Why this configuration can't be used (yet), or null when it can. */
    fun problem(config: NetworkConfig, settings: ProtocolSettings.Zerotier, device: String): String? = when (config.status) {
        NetworkConfig.STATUS_OK -> if (addresses(config, settings).isEmpty()) {
            "ZeroTier network ${networkName(config)} gave this device no IP address: assign one to device $device in the controller"
        } else {
            null
        }
        NetworkConfig.STATUS_ACCESS_DENIED ->
            "Device $device is not authorized on ZeroTier network ${networkName(config)}: authorize it in the network's controller (ZeroTier Central: Members)"
        NetworkConfig.STATUS_NOT_FOUND -> "ZeroTier network ${networkName(config)} does not exist"
        NetworkConfig.STATUS_CLIENT_TOO_OLD -> "ZeroTier network ${networkName(config)} needs a newer ZeroTier version"
        NetworkConfig.STATUS_PORT_ERROR -> "ZeroTier could not set up network ${networkName(config)}"
        NetworkConfig.STATUS_AUTHENTICATION_REQUIRED ->
            "ZeroTier network ${networkName(config)} needs a single sign-on login, which Pathfinder does not support yet"
        else -> null // still asking for the configuration
    }

    private fun networkName(config: NetworkConfig) =
        "%016x".format(config.networkId) + (config.name.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "")
}
