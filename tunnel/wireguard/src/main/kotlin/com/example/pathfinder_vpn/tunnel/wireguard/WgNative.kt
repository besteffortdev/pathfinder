package com.example.pathfinder_vpn.tunnel.wireguard

import android.content.Context
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.util.SharedLibraryLoader
import java.lang.reflect.Method

/**
 * wireguard-go from the official `tunnel` AAR, without its GoBackend (which insists on its own
 * VpnService). The JNI entry points are private statics on GoBackend, so they are reached by
 * reflection; app/src/main/keepRules keeps them through R8. Signatures checked against
 * tunnel 1.0.20260102: re-check when bumping the library.
 */
internal object WgNative {
    private val wgTurnOn = native("wgTurnOn", String::class.java, Int::class.java, String::class.java)
    private val wgTurnOff = native("wgTurnOff", Int::class.java)
    private val wgSocketV4 = native("wgGetSocketV4", Int::class.java)
    private val wgSocketV6 = native("wgGetSocketV6", Int::class.java)
    private val wgGetConfig = native("wgGetConfig", Int::class.java)

    @Volatile private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        SharedLibraryLoader.loadSharedLibrary(context, "wg-go")
        loaded = true
    }

    /** Takes ownership of [tunFd]. Returns a tunnel handle, negative on failure. */
    fun turnOn(interfaceName: String, tunFd: Int, uapi: String): Int = wgTurnOn.invoke(null, interfaceName, tunFd, uapi) as Int
    fun turnOff(handle: Int) { wgTurnOff.invoke(null, handle) }
    fun socketV4(handle: Int): Int = wgSocketV4.invoke(null, handle) as Int
    fun socketV6(handle: Int): Int = wgSocketV6.invoke(null, handle) as Int
    fun config(handle: Int): String? = wgGetConfig.invoke(null, handle) as String?

    private fun native(name: String, vararg parameters: Class<*>): Method =
        GoBackend::class.java.getDeclaredMethod(name, *parameters).apply { isAccessible = true }
}
