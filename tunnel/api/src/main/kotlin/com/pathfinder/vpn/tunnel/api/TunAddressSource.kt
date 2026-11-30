package com.pathfinder.vpn.tunnel.api

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The addresses (CIDR) the running tunnel gave this device, for Home; empty without a tunnel or on a blocking tun. */
@Singleton
class TunAddressSource @Inject constructor() {
    private val _addresses = MutableStateFlow<List<String>>(emptyList())
    val addresses: StateFlow<List<String>> = _addresses.asStateFlow()

    fun set(addresses: List<String>) {
        _addresses.value = addresses
    }
}

/** "10.2.0.2/32" → "10.2.0.2"; a wider prefix stays ("10.8.0.6/24"), as it tells the subnet. */
fun displayAddress(cidr: String): String {
    val slash = cidr.indexOf('/')
    if (slash < 0) return cidr
    val prefix = cidr.substring(slash + 1).toIntOrNull()
    val host = if (':' in cidr) 128 else 32
    return if (prefix == null || prefix == host) cidr.substring(0, slash) else cidr
}
