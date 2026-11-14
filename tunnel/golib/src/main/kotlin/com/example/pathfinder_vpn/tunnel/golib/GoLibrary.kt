package com.example.pathfinder_vpn.tunnel.golib

import android.content.Context

/**
 * libgojni.so: every Go engine in one library, since a process can hold only one Go runtime
 * (design 6.6). WireGuard calls it through its own JNI functions, the mesh clients through the
 * gobind classes generated into this package.
 */
object GoLibrary {
    @Volatile private var loaded = false
    @Volatile private var bound = false

    /** Loads the library. Throws [UnsatisfiedLinkError] when it is missing for this ABI. */
    fun load() {
        if (loaded) return
        synchronized(this) {
            if (!loaded) System.loadLibrary("gojni")
            loaded = true
        }
    }

    /** Before the first gobind call: gives Go the application context, as gomobile apps do. */
    fun bind(context: Context) {
        if (bound) return
        synchronized(this) {
            if (!bound) go.Seq.setContext(context.applicationContext)
            bound = true
        }
    }
}
