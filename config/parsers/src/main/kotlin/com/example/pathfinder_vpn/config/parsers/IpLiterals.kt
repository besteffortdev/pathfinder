package com.example.pathfinder_vpn.config.parsers

import java.net.InetAddress

/** IP address checks that never trigger a DNS lookup. */
object IpLiterals {
    private val IPV4 = Regex("""(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})""")

    fun isIpv4(value: String) = IPV4.matchEntire(value)?.groupValues?.drop(1)?.all { it.toInt() <= 255 } == true

    /** The character filter guarantees getByName only parses. */
    fun isIpv6(value: String) = ':' in value &&
        value.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' || it == ':' || it == '.' } &&
        runCatching { InetAddress.getByName(value) }.isSuccess

    fun isIp(value: String) = isIpv4(value) || isIpv6(value)

    /** 32 for IPv4, 128 for IPv6, null when [address] is not an IP address. */
    fun maxPrefix(address: String): Int? = if (isIpv4(address)) 32 else if (isIpv6(address)) 128 else null

    /** "10.0.0.0/8", "fd00::/64", or a bare address (a host route). */
    fun isCidr(value: String): Boolean {
        val max = maxPrefix(value.substringBefore('/')) ?: return false
        return '/' !in value || value.substringAfter('/').toIntOrNull()?.let { it in 0..max } == true
    }
}
