package com.example.pathfinder_vpn.config.parsers

import java.net.InetAddress
import java.util.Base64

/** A wg-quick configuration (file or QR code) with the key material still inline. */
data class WireGuardConf(
    val privateKey: String,
    val addresses: List<String>,
    val dnsServers: List<String> = emptyList(),
    val searchDomains: List<String> = emptyList(),
    val listenPort: Int? = null,
    val mtu: Int? = null,
    val peers: List<Peer>,
) {
    data class Peer(
        val publicKey: String,
        val presharedKey: String? = null,
        val endpoint: String,
        val allowedIps: List<String>,
        val persistentKeepalive: Int? = null,
    )
}

/** The message is shown to the user as is. */
class ConfParseException(message: String) : Exception(message)

object WireGuardConfParser {
    fun parse(text: String): Result<WireGuardConf> = try {
        Result.success(parseOrThrow(text))
    } catch (e: ConfParseException) {
        Result.failure(e)
    }

    private class Section(val name: String) {
        val values = HashMap<String, MutableList<String>>()
        fun scalar(key: String): String? = values[key]?.last()
        fun list(key: String): List<String> =
            values[key].orEmpty().flatMap { it.split(',') }.map(String::trim).filter(String::isNotEmpty)
    }

    private fun parseOrThrow(text: String): WireGuardConf {
        val sections = readSections(text)
        val iface = sections.singleOrNull { it.name == INTERFACE }
            ?: fail("Expected exactly one [Interface] section")
        val peers = sections.filter { it.name == PEER }.map(::peer)
        if (peers.isEmpty()) fail("At least one [Peer] section is required")

        val addresses = iface.list("address").onEach { cidr(it, "Address") }
        if (addresses.isEmpty()) fail("[Interface] needs an Address")
        // wg-quick: a DNS entry that is not an IP address is a search domain.
        val (dnsServers, searchDomains) = iface.list("dns").partition(::isIpLiteral)

        return WireGuardConf(
            privateKey = key(iface.scalar("privatekey") ?: fail("[Interface] needs a PrivateKey"), "PrivateKey"),
            addresses = addresses,
            dnsServers = dnsServers,
            searchDomains = searchDomains,
            listenPort = iface.scalar("listenport")?.let { int(it, "ListenPort", 1..65535) },
            mtu = iface.scalar("mtu")?.let { int(it, "MTU", 576..65535) },
            peers = peers,
        )
    }

    private fun readSections(text: String): List<Section> {
        val sections = mutableListOf<Section>()
        text.removePrefix("﻿").lineSequence().forEachIndexed { index, raw ->
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) return@forEachIndexed
            val where = "Line ${index + 1}"
            if (line.startsWith('[') && line.endsWith(']')) {
                val name = line.substring(1, line.length - 1).trim().lowercase()
                if (name != INTERFACE && name != PEER) fail("$where: unknown section [$name]")
                sections += Section(name)
                return@forEachIndexed
            }
            val section = sections.lastOrNull() ?: fail("$where: expected [Interface] first")
            if ('=' !in line) fail("$where: expected 'Setting = value'")
            // Split on the first '=' only: base64 keys end in '='.
            val name = line.substringBefore('=').trim()
            val known = if (section.name == INTERFACE) INTERFACE_KEYS else PEER_KEYS
            if (name.lowercase() !in known) fail("$where: unknown setting '$name' in [${section.name}]")
            section.values.getOrPut(name.lowercase()) { mutableListOf() } += line.substringAfter('=').trim()
        }
        return sections
    }

    private fun peer(section: Section): WireGuardConf.Peer {
        val endpoint = section.scalar("endpoint") ?: fail("[Peer] needs an Endpoint")
        val host = if (endpoint.startsWith('[')) endpoint.substringBefore("]:").drop(1) else endpoint.substringBeforeLast(':')
        val port = endpoint.substringAfterLast(':', "").toIntOrNull()
        if (host.isEmpty() || ' ' in host || port == null || port !in 1..65535 || (endpoint.startsWith('[') && !isIpv6(host))) {
            fail("Endpoint '$endpoint' must be host:port")
        }
        val keepalive = section.scalar("persistentkeepalive")?.takeUnless { it.equals("off", ignoreCase = true) }
        return WireGuardConf.Peer(
            publicKey = key(section.scalar("publickey") ?: fail("[Peer] needs a PublicKey"), "PublicKey"),
            presharedKey = section.scalar("presharedkey")?.let { key(it, "PresharedKey") },
            endpoint = endpoint,
            allowedIps = section.list("allowedips").onEach { cidr(it, "AllowedIPs") },
            persistentKeepalive = keepalive?.let { int(it, "PersistentKeepalive", 0..65535) }?.takeIf { it > 0 },
        )
    }

    private fun key(value: String, what: String): String {
        val bytes = try { Base64.getDecoder().decode(value) } catch (_: IllegalArgumentException) { null }
        if (bytes?.size != 32) fail("$what is not a valid WireGuard key")
        return value
    }

    private fun int(value: String, what: String, range: IntRange): Int =
        value.toIntOrNull()?.takeIf { it in range } ?: fail("$what must be a number from ${range.first} to ${range.last}")

    private fun cidr(value: String, what: String) {
        val address = value.substringBefore('/')
        val max = if (isIpv4(address)) 32 else if (isIpv6(address)) 128 else fail("$what: '$value' is not an IP address")
        if ('/' in value && value.substringAfter('/').toIntOrNull()?.takeIf { it in 0..max } == null) {
            fail("$what: '$value' has an invalid prefix length")
        }
    }

    private fun isIpLiteral(value: String) = isIpv4(value) || isIpv6(value)

    private fun isIpv4(value: String) =
        IPV4.matchEntire(value)?.groupValues?.drop(1)?.all { it.toInt() <= 255 } == true

    /** The character filter guarantees getByName only parses and never does a DNS lookup. */
    private fun isIpv6(value: String) = ':' in value &&
        value.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' || it == ':' || it == '.' } &&
        runCatching { InetAddress.getByName(value) }.isSuccess

    private fun fail(message: String): Nothing = throw ConfParseException(message)

    private const val INTERFACE = "interface"
    private const val PEER = "peer"
    private val IPV4 = Regex("""(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})""")

    // wg-quick host settings (routing table, hooks) have no meaning on Android and are skipped.
    // TODO(Phase 4): map IncludedApplications / ExcludedApplications to SplitTunnel.
    private val INTERFACE_KEYS = setOf(
        "privatekey", "address", "dns", "listenport", "mtu",
        "table", "fwmark", "saveconfig", "preup", "postup", "predown", "postdown",
        "includedapplications", "excludedapplications",
    )
    private val PEER_KEYS = setOf("publickey", "presharedkey", "endpoint", "allowedips", "persistentkeepalive")
}
