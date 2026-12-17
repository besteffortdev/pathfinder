package com.pathfinder.vpn.tunnel.openvpn

/** Only retain recognized data-channel cipher names. */
internal fun openVpnDataCipher(line: String): String? {
    val marker = "Data Channel: cipher '"
    if (marker !in line) return null
    val name = line.substringAfter(marker).substringBefore("'", "")
    return name.takeIf { DATA_CIPHER.matches(it) }
}

private val DATA_CIPHER = Regex("AES-(128|192|256)-(GCM|CBC)|CHACHA20-POLY1305")
