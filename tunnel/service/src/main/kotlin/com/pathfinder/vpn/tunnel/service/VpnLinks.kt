package com.pathfinder.vpn.tunnel.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Android can reuse an interface name on a different network or change it on the same network. */
internal data class VpnLink(val handle: Long, val name: String)

/** Updates run serially on the connectivity callback thread. Retired networks may still send callbacks. */
internal class VpnLinks {
    private var active: Long? = null
    private val link = MutableStateFlow<VpnLink?>(null)
    val current = link.asStateFlow()

    fun available(handle: Long) {
        if (handle == active) return
        active = handle
        link.value = null
    }

    fun properties(handle: Long, name: String?) {
        if (handle == active) link.value = name?.let { VpnLink(handle, it) }
    }

    fun lost(handle: Long) {
        if (handle != active) return
        active = null
        link.value = null
    }
}
