package com.pathfinder.vpn.tunnel.api

import java.math.BigInteger
import java.net.InetAddress

/**
 * Route arithmetic for split tunneling (design section 7.2). Android 13+ can exclude routes
 * natively; Android 11 and 12 get the complement as plain routes instead.
 */
object RouteCalculator {
    /** What "allow LAN" excludes: private, link-local and multicast ranges, IPv4 and IPv6. */
    val LAN = listOf(
        "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "224.0.0.0/4",
        "fc00::/7", "fe80::/10", "ff00::/8",
    )

    /** True for "address/prefix" with an IPv4 or IPv6 literal and a prefix that fits it. */
    fun isCidr(text: String): Boolean = parse(text) != null

    /** [routes] minus [excluded], as CIDRs. Unparseable entries are dropped. */
    fun subtract(routes: List<String>, excluded: List<String>): List<String> {
        val cuts = excluded.mapNotNull(::parse)
        return routes.mapNotNull(::parse)
            .flatMap { route -> cuts.fold(listOf(route)) { pieces, cut -> pieces.flatMap { it - cut } } }
            .distinct()
            .map(Prefix::toString)
    }

    /** [ranges] with [addresses] cut out; ranges that hold none of them stay as they are. */
    fun without(ranges: List<String>, addresses: List<String>): List<String> {
        val cuts = addresses.mapNotNull(::parse)
        return ranges.flatMap { range ->
            val prefix = parse(range)
            if (prefix == null || cuts.none { it in prefix }) listOf(range) else subtract(listOf(range), addresses)
        }
    }

    private fun parse(text: String): Prefix? {
        val address = text.substringBefore('/').trim()
        if (address.isEmpty() || address.any { !it.isLetterOrDigit() && it != '.' && it != ':' }) return null
        if (address.any { it.isLetter() && it.lowercaseChar() !in 'a'..'f' }) return null // never a DNS lookup
        val bytes = try {
            InetAddress.getByName(address).address
        } catch (_: Exception) {
            return null
        }
        val bits = bytes.size * 8
        val length = if ('/' in text) text.substringAfter('/').trim().toIntOrNull() ?: return null else bits
        if (length !in 0..bits) return null
        return Prefix(bytes.size == 16, BigInteger(1, bytes), length).normalized()
    }

    private data class Prefix(val v6: Boolean, val start: BigInteger, val length: Int) {
        val bits get() = if (v6) 128 else 32
        private val hostBits get() = bits - length

        fun normalized() = copy(start = start.shiftRight(hostBits).shiftLeft(hostBits))

        operator fun contains(other: Prefix) =
            v6 == other.v6 && other.length >= length && other.start.shiftRight(hostBits) == start.shiftRight(hostBits)

        /** This prefix without [cut]: unchanged, gone, or split into the halves that avoid it. */
        operator fun minus(cut: Prefix): List<Prefix> = when {
            cut in this && cut.length == length -> emptyList()
            this in cut -> emptyList()
            cut !in this -> listOf(this)
            else -> {
                val half = Prefix(v6, start, length + 1)
                listOf(half, half.copy(start = start.setBit(hostBits - 1))).flatMap { it - cut }
            }
        }

        override fun toString(): String {
            val raw = start.toByteArray()
            val size = bits / 8
            val bytes = ByteArray(size) { i -> raw.getOrElse(raw.size - size + i) { 0 } }
            return "${InetAddress.getByAddress(bytes).hostAddress}/$length"
        }
    }
}
