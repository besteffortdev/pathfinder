package com.example.pathfinder_vpn.tunnel.packet

import java.net.InetAddress
import java.nio.ByteBuffer

/**
 * Well-known public DNS-over-HTTPS servers, blocked when
 * [com.example.pathfinder_vpn.core.model.FilterPolicy.blockDoh] is on:
 * - by name (subdomains included): apps that use DoH resolve these names with ordinary DNS first,
 *   and a blocked answer makes browsers fall back to the system resolver, which the filter sees;
 * - by address, for apps that have the server's address built in and never look it up: HTTPS
 *   (TCP and QUIC on port 443) to these addresses is refused. Plain DNS on port 53 to them still
 *   works, since the filter answers it.
 *
 * Only names and addresses that serve DNS alone, never a provider's website or a shared CDN.
 * A provider whose name the user allows, or that serves the configured DoH URL, is left alone.
 */
internal object DohServers {
    class Provider(val names: List<String>, val addresses: List<String>)

    val PROVIDERS = listOf(
        Provider(
            listOf("dns.google", "dns.google.com"),
            listOf("8.8.8.8", "8.8.4.4", "2001:4860:4860::8888", "2001:4860:4860::8844"),
        ),
        // 1.1.1.1, families, Chrome's and Firefox's endpoints, Zero Trust gateways
        Provider(
            listOf("cloudflare-dns.com", "one.one.one.one", "cloudflare-gateway.com"),
            listOf(
                "1.1.1.1", "1.0.0.1", "1.1.1.2", "1.0.0.2", "1.1.1.3", "1.0.0.3",
                "2606:4700:4700::1111", "2606:4700:4700::1001", "2606:4700:4700::1112",
                "2606:4700:4700::1002", "2606:4700:4700::1113", "2606:4700:4700::1003",
            ),
        ),
        Provider(
            listOf("dns.quad9.net", "dns9.quad9.net", "dns10.quad9.net", "dns11.quad9.net", "dns12.quad9.net"),
            listOf(
                "9.9.9.9", "149.112.112.112", "9.9.9.10", "149.112.112.10", "9.9.9.11", "149.112.112.11",
                "2620:fe::fe", "2620:fe::9", "2620:fe::10", "2620:fe::fe:10", "2620:fe::11", "2620:fe::fe:11",
            ),
        ),
        Provider(
            listOf("doh.opendns.com", "doh.familyshield.opendns.com", "doh.sandbox.opendns.com"),
            listOf("208.67.222.222", "208.67.220.220", "208.67.222.123", "208.67.220.123", "2620:119:35::35", "2620:119:53::53"),
        ),
        // Public, family, unfiltered, private ids under d.
        Provider(
            listOf(
                "dns.adguard-dns.com", "family.adguard-dns.com", "unfiltered.adguard-dns.com", "d.adguard-dns.com",
                "dns.adguard.com", "dns-family.adguard.com", "dns-unfiltered.adguard.com",
            ),
            listOf(
                "94.140.14.14", "94.140.15.15", "94.140.14.15", "94.140.15.16", "94.140.14.140", "94.140.14.141",
                "2a10:50c0::ad1:ff", "2a10:50c0::ad2:ff", "2a10:50c0::bad1:ff", "2a10:50c0::bad2:ff",
                "2a10:50c0::1:ff", "2a10:50c0::2:ff",
            ),
        ),
        // NextDNS answers on per-user addresses: names only.
        Provider(listOf("dns.nextdns.io", "dns1.nextdns.io", "dns2.nextdns.io"), emptyList()),
        Provider(listOf("dns.controld.com", "freedns.controld.com"), listOf("76.76.2.0", "76.76.10.0")),
        Provider(
            listOf("dns.mullvad.net", "doh.mullvad.net"),
            listOf("194.242.2.2", "194.242.2.3", "194.242.2.4", "194.242.2.5", "194.242.2.6", "194.242.2.9"),
        ),
        Provider(
            listOf("doh.cleanbrowsing.org"),
            listOf("185.228.168.9", "185.228.169.9", "185.228.168.10", "185.228.169.11", "185.228.168.168", "185.228.169.168"),
        ),
        Provider(listOf("doh.dns.sb", "doh.sb"), listOf("185.222.222.222", "45.11.45.11")),
        Provider(listOf("doh.xfinity.com"), emptyList()),
        Provider(listOf("doh.libredns.gr"), emptyList()),
        Provider(listOf("doh.applied-privacy.net"), emptyList()),
        Provider(listOf("dns.switch.ch"), emptyList()),
        Provider(listOf("dns.digitale-gesellschaft.ch"), emptyList()),
        Provider(listOf("dns.alidns.com"), listOf("223.5.5.5", "223.6.6.6", "2400:3200::1", "2400:3200:baba::1")),
        Provider(listOf("doh.pub", "dns.pub"), listOf("1.12.12.12", "120.53.53.53")),
        Provider(listOf("doh.360.cn"), emptyList()),
        Provider(listOf("wikimedia-dns.org"), emptyList()),
        Provider(listOf("dns.njal.la"), emptyList()),
        Provider(listOf("doh.ffmuc.net"), emptyList()),
    )

    val NAMES: List<String> = PROVIDERS.flatMap { it.names }

    /** Port refused on [PROVIDERS]' addresses: DoH over TCP and over QUIC. */
    const val HTTPS_PORT = 443

    /**
     * Firefox's canary domain: an NXDOMAIN answer tells Firefox the network filters DNS, and its
     * automatic DoH stays off (https://support.mozilla.org/kb/canary-domain-use-application-dnsnet).
     */
    const val FIREFOX_CANARY = "use-application-dns.net"
}

/**
 * Addresses as the two longs [PacketView.addressHi]/[PacketView.addressLo] give (IPv4 mapped into
 * IPv6), looked up without allocating: the packet path asks for every HTTPS packet.
 */
internal class AddressSet private constructor(private val lo: LongArray, private val hi: LongArray) {
    val size get() = lo.size

    operator fun contains(address: Pair<Long, Long>) = contains(address.first, address.second)

    fun contains(addressHi: Long, addressLo: Long): Boolean {
        var i = lo.binarySearch(addressLo)
        if (i < 0) return false
        while (i > 0 && lo[i - 1] == addressLo) i--
        while (i < lo.size && lo[i] == addressLo) {
            if (hi[i] == addressHi) return true
            i++
        }
        return false
    }

    companion object {
        val EMPTY = AddressSet(LongArray(0), LongArray(0))

        /** IP literals only: nothing is looked up. */
        fun of(literals: Collection<String>): AddressSet {
            val keys = literals.mapNotNull(::key).distinct().sortedBy { it.second }
            return AddressSet(LongArray(keys.size) { keys[it].second }, LongArray(keys.size) { keys[it].first })
        }

        /** Hi and lo of an IP literal, or null if [text] is not one. */
        fun key(text: String): Pair<Long, Long>? {
            if (text.isEmpty() || !(text.contains(':') || text.all { it.isDigit() || it == '.' })) return null
            val bytes = runCatching { InetAddress.getByName(text.removePrefix("[").removeSuffix("]")).address }.getOrNull() ?: return null
            return when (bytes.size) {
                4 -> 0L to ((0xFFFFL shl 32) or (ByteBuffer.wrap(bytes).int.toLong() and 0xFFFFFFFFL))
                16 -> ByteBuffer.wrap(bytes).let { it.long to it.long }
                else -> null
            }
        }
    }
}
