package com.example.pathfinder_vpn.tunnel.openvpn

import com.example.pathfinder_vpn.tunnel.api.TunConfig
import java.util.Base64

/** What the session needs from the engine: the socket, the VpnService and the KeyChain key. */
internal interface ManagementHost {
    fun send(command: String)

    /** Establishes the tun and sends [command] with its descriptor attached. False if establishing failed. */
    fun sendWithTun(command: String, config: TunConfig): Boolean

    /** Protects the socket whose descriptor came with the last message, keeping it out of the tunnel. */
    fun protectReceived(): Boolean

    /** Signs with the client certificate's key; [algorithm] is OpenVPN's, e.g. "RSA_PKCS1_PADDING". */
    fun sign(data: ByteArray, algorithm: String): ByteArray
}

internal data class Credentials(val username: String, val password: String)

/**
 * The OpenVPN side of the management interface (doc/management-notes.txt), including the
 * Android extensions: OpenVPN cannot open a tun or protect a socket itself, so it asks with
 * NEED-OK and the app answers with file descriptors over the unix socket.
 */
internal class ManagementSession(
    private val sessionName: String,
    private val credentials: Credentials?,
    private val keyPassword: String?,
    /** PEM of the KeyChain certificate, for management-external-cert. */
    private val certificatePem: String?,
    private val host: ManagementHost,
) {
    sealed interface Event {
        data class Connected(val config: TunConfig) : Event
        data class Reconnecting(val reason: String) : Event
        data class Failed(val reason: String) : Event
        data class Bytes(val rx: Long, val tx: Long) : Event
    }

    /** Addresses, routes and DNS pushed since the last tun was opened. */
    private class Negotiation {
        val addresses = mutableListOf<String>()
        val routes = linkedSetOf<String>()
        val excluded = linkedSetOf<String>()
        val dns = mutableListOf<String>()
        val domains = mutableListOf<String>()
        var mtu: Int? = null
    }

    private var pending = Negotiation()
    private var current: TunConfig? = null
    private val log = ArrayDeque<String>()

    /** The last error OpenVPN logged, for a failure message more useful than "exited". */
    val lastError: String? get() = log.lastOrNull()

    fun onLine(line: String): Event? {
        if (!line.startsWith('>')) return null // SUCCESS:/ERROR: replies to our commands
        val type = line.substring(1).substringBefore(':')
        val body = line.substringAfter(':', "")
        return when (type) {
            "HOLD" -> {
                listOf("version 3", "bytecount 5", "state on", "log on", "hold release").forEach(host::send)
                null
            }
            "PASSWORD" -> password(body)
            "NEED-OK" -> needOk(body)
            "STATE" -> state(body)
            "BYTECOUNT" -> body.split(',').let { parts ->
                val rx = parts.getOrNull(0)?.toLongOrNull()
                val tx = parts.getOrNull(1)?.toLongOrNull()
                if (rx != null && tx != null) Event.Bytes(rx, tx) else null
            }
            "PK_SIGN" -> sign(body)
            "NEED-CERTIFICATE" -> {
                val pem = certificatePem ?: return Event.Failed("The server asked for a client certificate, but the profile has none")
                host.send("certificate\n${pem.trim()}\nEND")
                null
            }
            "LOG" -> {
                // >LOG:time,flags,message: keep fatal (F) and non-fatal (N) errors.
                val parts = body.split(',', limit = 3)
                if (parts.size == 3 && parts[1].any { it == 'F' || it == 'N' }) remember(parts[2])
                null
            }
            "FATAL" -> Event.Failed(body.ifBlank { lastError ?: "OpenVPN stopped" })
            else -> null
        }
    }

    private fun remember(message: String) {
        log.addLast(message)
        if (log.size > LOG_LINES) log.removeFirst()
    }

    private fun password(body: String): Event? {
        val what = QUOTED.find(body)?.groupValues?.get(1) ?: return null
        return when {
            body.startsWith("Verification Failed") -> when {
                "CRV1" in body -> Event.Failed("The server asks for a one-time code, which this version does not support yet")
                what == "Auth" -> Event.Failed("The server rejected the username or password")
                what == "Private Key" -> Event.Failed("The private key passphrase is wrong")
                else -> Event.Failed("The server rejected the $what password")
            }
            !body.startsWith("Need") -> null // Auth-Token and other notices
            what == "Auth" -> when {
                " SC:" in body -> Event.Failed("The server asks for a one-time code, which this version does not support yet")
                credentials == null -> Event.Failed("Enter the username and password for $sessionName first")
                else -> {
                    host.send("username \"Auth\" ${quote(credentials.username)}")
                    host.send("password \"Auth\" ${quote(credentials.password)}")
                    null
                }
            }
            what == "Private Key" -> {
                val passphrase = keyPassword ?: return Event.Failed("The private key is encrypted and the profile has no passphrase")
                host.send("password \"Private Key\" ${quote(passphrase)}")
                null
            }
            else -> Event.Failed("OpenVPN asks for a '$what' password, which this version does not support")
        }
    }

    /** >NEED-OK:Need 'NAME' confirmation MSG:argument */
    private fun needOk(body: String): Event? {
        val name = QUOTED.find(body)?.groupValues?.get(1) ?: return null
        val arg = body.substringAfter("MSG:", "").trim()
        fun ok() = host.send("needok '$name' ok")
        when (name) {
            "PROTECTFD" -> {
                if (!host.protectReceived()) remember("Could not keep the connection to the server out of the tunnel")
                ok()
            }
            "IFCONFIG" -> {
                ifconfig(arg)
                ok()
            }
            "IFCONFIG6" -> {
                arg.split(' ').first().takeIf { '/' in it }?.let { pending.addresses += it }
                ok()
            }
            "ROUTE" -> {
                route(arg)
                ok()
            }
            "ROUTE6" -> {
                val parts = arg.split(' ')
                val cidr = parts.first()
                if (parts.size > 1 && !isTun(parts.last())) pending.excluded += cidr else pending.routes += cidr
                ok()
            }
            "DNSSERVER", "DNS6SERVER" -> {
                pending.dns += arg
                ok()
            }
            "DNSDOMAIN" -> {
                pending.domains += arg
                ok()
            }
            "PERSIST_TUN_ACTION" -> {
                // Same settings as the open tun: keep it. Otherwise open the new one before
                // closing the old, so nothing leaks in between.
                val same = current != null && build() == current
                if (same) pending = Negotiation()
                host.send("needok '$name' ${if (same) "NOACTION" else "OPEN_BEFORE_CLOSE"}")
            }
            "OPENTUN" -> {
                val config = build()
                if (!host.sendWithTun("needok '$name' ok", config)) {
                    host.send("needok '$name' cancel")
                    return Event.Failed("Android did not allow the VPN interface")
                }
                current = config
                pending = Negotiation()
            }
            else -> ok() // e.g. HTTPPROXY: nothing to do on our side
        }
        return null
    }

    /** IFCONFIG: "local netmask-or-peer mtu topology". */
    private fun ifconfig(arg: String) {
        val parts = arg.split(' ')
        val local = parts.getOrNull(0) ?: return
        val second = parts.getOrNull(1)
        pending.mtu = parts.getOrNull(2)?.toIntOrNull()
        val prefix = when (parts.getOrNull(3)) {
            "net30" -> 30
            "p2p" -> 32
            else -> second?.let(Ipv4::prefixOf) ?: 32
        }
        pending.addresses += "$local/$prefix"
        // The interface's own subnet is reached through the tunnel.
        if (prefix < 32) pending.routes += "${Ipv4.network(local, prefix)}/$prefix"
        if (parts.getOrNull(3) == "p2p" && second != null) pending.routes += "$second/32"
    }

    /**
     * ROUTE: "network netmask gateway dev android-gw". Android's OpenVPN tags every route with the
     * pseudo interface android-gw, so the device says nothing; routes to net_gateway (outside the
     * tunnel) have the pseudo gateway 127.100.103.119 ("127.d.g.w", route.c get_default_gateway).
     */
    private fun route(arg: String) {
        val parts = arg.split(' ')
        val network = parts.getOrNull(0) ?: return
        val prefix = parts.getOrNull(1)?.let(Ipv4::prefixOf) ?: return
        val cidr = "${Ipv4.network(network, prefix)}/$prefix"
        if (parts.getOrNull(2) == NET_GATEWAY) pending.excluded += cidr else pending.routes += cidr
    }

    private fun build() = TunConfig(
        sessionName = sessionName,
        addresses = pending.addresses.toList(),
        routes = pending.routes.toList(),
        dnsServers = pending.dns.toList(),
        searchDomains = pending.domains.toList(),
        mtu = pending.mtu,
        excludedRoutes = pending.excluded.toList(),
    )

    /** >STATE:time,NAME,detail,local,remote,... */
    private fun state(body: String): Event? {
        val parts = body.split(',')
        val detail = parts.getOrNull(2).orEmpty()
        return when (parts.getOrNull(1)) {
            "CONNECTED" -> current?.let { Event.Connected(it) } ?: Event.Failed("OpenVPN connected without opening the VPN interface")
            "RECONNECTING" -> Event.Reconnecting(detail.ifEmpty { "reconnecting" })
            "EXITING" -> Event.Failed(
                when (detail) {
                    "auth-failure" -> "The server rejected the username or password"
                    else -> lastError ?: "OpenVPN stopped ($detail)"
                },
            )
            else -> null
        }
    }

    /** >PK_SIGN:base64,ALGORITHM (management client version 2 and later). */
    private fun sign(body: String): Event? {
        val data = Base64.getDecoder().decode(body.substringBefore(','))
        val algorithm = body.substringAfter(',', "RSA_PKCS1_PADDING")
        val signature = try {
            host.sign(data, algorithm)
        } catch (e: Exception) {
            host.send("pk-sig\nEND")
            return Event.Failed("The client certificate could not sign: ${e.message}")
        }
        host.send("pk-sig\n${Base64.getEncoder().encodeToString(signature)}\nEND")
        return null
    }

    private fun isTun(device: String) = device.startsWith("tun") || device == "vpnservice-tun" || device == "(null)"

    companion object {
        private val QUOTED = Regex("'([^']*)'")
        /** OpenVPN's stand-in for the default gateway on Android. */
        private const val NET_GATEWAY = "127.100.103.119"
        private const val LOG_LINES = 20

        /** A management-interface string argument. */
        fun quote(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }
}

internal object Ipv4 {
    private fun parse(address: String): Long? {
        val parts = address.split('.')
        if (parts.size != 4) return null
        return parts.fold(0L) { acc, part -> (acc shl 8) or (part.toIntOrNull()?.takeIf { it in 0..255 } ?: return null).toLong() }
    }

    private fun format(value: Long) = (3 downTo 0).joinToString(".") { ((value shr (it * 8)) and 0xFF).toString() }

    /** 255.255.255.0 -> 24; null when [mask] is not a contiguous netmask (e.g. a peer address). */
    fun prefixOf(mask: String): Int? {
        val value = parse(mask) ?: return null
        val prefix = java.lang.Long.bitCount(value)
        val expected = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        return prefix.takeIf { value == expected }
    }

    fun network(address: String, prefix: Int): String {
        val value = parse(address) ?: return address
        val mask = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        return format(value and mask)
    }
}
