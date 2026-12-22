package com.pathfinder.vpn.tunnel.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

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

/** Waits for Android to report the newest tun. An engine may rebuild its tun during the wait (NetBird, Tailscale). */
internal class PendingRoutes(private val links: StateFlow<VpnLink?>) {
    // Compared by identity: two rebuilds can replace the same link.
    private class Pending(val previous: VpnLink?)

    private val pending = MutableStateFlow<Pending?>(null)

    /** A new tun was established over [previous] (null: there was none). */
    fun replaced(previous: VpnLink?) {
        pending.value = Pending(previous)
    }

    /** Returns once the newest tun is reported, at once when none is pending. The caller bounds the time. */
    suspend fun await() {
        while (true) {
            val newest = pending.value ?: return
            combine(pending, links) { now, link -> now !== newest || (link != null && link != newest.previous) }.first { it }
            if (pending.compareAndSet(newest, null)) return
        }
    }
}
