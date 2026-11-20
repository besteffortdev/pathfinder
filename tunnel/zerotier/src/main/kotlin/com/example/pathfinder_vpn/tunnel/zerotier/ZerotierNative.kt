package com.example.pathfinder_vpn.tunnel.zerotier

/**
 * The ZeroTier core (libzerotier.so, src/main/cpp/zerotier_jni.cpp). The core has no threads:
 * it calls [Callbacks] only from inside these calls, on the calling thread. Calls may come from
 * several threads at once (the core locks internally, as in ZeroTier's own service).
 *
 * The `process*` and [backgroundTasks] calls return the time (ms) by which [backgroundTasks]
 * must run again, or a negative result code when the node failed for good.
 */
internal object ZerotierNative {
    interface Callbacks {
        /** A stored object ([StateType]); null when there is none. */
        fun stateGet(type: Int, id0: Long, id1: Long): ByteArray?

        /** Stores an object; null data deletes it. */
        fun statePut(type: Int, id0: Long, id1: Long, data: ByteArray?)

        /** Sends a UDP packet to [address] (4 or 16 bytes) and [port]. */
        fun wireSend(address: ByteArray, port: Int, data: ByteArray, ttl: Int): Boolean

        /** An Ethernet frame for this device (MACs in the low 48 bits). */
        fun frame(networkId: Long, sourceMac: Long, destMac: Long, etherType: Int, data: ByteArray)

        /** The network came up, changed or went down ([ConfigOperation]); [config] as in [ZerotierConfig.parse]. 0 = accepted. */
        fun networkConfig(networkId: Long, operation: Int, config: String?): Int

        /** [Event] codes; [message] for traces. */
        fun event(event: Int, message: String?)
    }

    object StateType {
        const val IDENTITY_PUBLIC = 1
        const val IDENTITY_SECRET = 2
        const val PLANET = 3
        const val MOON = 4
        const val PEER = 5
        const val NETWORK_CONFIG = 6
    }

    object ConfigOperation {
        const val UP = 1
        const val UPDATE = 2
        const val DOWN = 3
        const val DESTROY = 4
    }

    object Event {
        const val UP = 0
        const val OFFLINE = 1
        const val ONLINE = 2
        const val DOWN = 3
        const val IDENTITY_COLLISION = 4
        const val TRACE = 5
    }

    @Volatile private var loaded = false

    /** Loads libzerotier.so; throws UnsatisfiedLinkError when it is missing for this ABI. */
    fun load() {
        if (loaded) return
        synchronized(this) {
            if (!loaded) {
                System.loadLibrary("zerotier")
                loaded = true
            }
        }
    }

    /** A new node: loads or creates its identity through [callbacks]. Throws IllegalStateException. */
    @JvmStatic external fun create(callbacks: Callbacks, now: Long): Long
    @JvmStatic external fun delete(node: Long)
    /** This device's 40-bit ZeroTier address. */
    @JvmStatic external fun address(node: Long): Long
    @JvmStatic external fun join(node: Long, networkId: Long): Int
    @JvmStatic external fun leave(node: Long, networkId: Long): Int
    @JvmStatic external fun orbit(node: Long, worldId: Long, seed: Long): Int
    @JvmStatic external fun processWirePacket(node: Long, now: Long, address: ByteArray, port: Int, data: ByteArray, length: Int): Long
    @JvmStatic external fun processFrame(
        node: Long, now: Long, networkId: Long, sourceMac: Long, destMac: Long, etherType: Int,
        data: ByteArray, offset: Int, length: Int,
    ): Long
    @JvmStatic external fun backgroundTasks(node: Long, now: Long): Long
    @JvmStatic external fun subscribe(node: Long, networkId: Long, mac: Long, adi: Long): Int
    @JvmStatic external fun unsubscribe(node: Long, networkId: Long, mac: Long, adi: Long): Int
    /** A local address (and our UDP port) the core tells peers about, for direct paths on the same LAN. */
    @JvmStatic external fun addLocalAddress(node: Long, address: ByteArray, port: Int)
    @JvmStatic external fun clearLocalAddresses(node: Long)
    /** Reaches at least one root. */
    @JvmStatic external fun online(node: Long): Boolean
    @JvmStatic external fun version(): String
}
