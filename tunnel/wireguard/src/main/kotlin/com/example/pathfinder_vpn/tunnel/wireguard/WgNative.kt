package com.example.pathfinder_vpn.tunnel.wireguard

/**
 * libwg-go.so: wireguard-go built by this module (src/main/go, `:tunnel:wireguard:buildWireguardGo`).
 * Its tun is the VpnService tun or, with the packet filter, a datagram socket (detected natively).
 */
internal object WgNative {
    @Volatile private var loaded = false

    fun load() {
        if (loaded) return
        synchronized(this) {
            if (!loaded) System.loadLibrary("wg-go")
            loaded = true
        }
    }

    /** Takes ownership of [fd]. [mtu] is used for a socket. Returns a tunnel handle, negative on failure. */
    @JvmStatic external fun wgTurnOn(fd: Int, mtu: Int, settings: String): Int
    @JvmStatic external fun wgTurnOff(handle: Int)
    @JvmStatic external fun wgGetSocketV4(handle: Int): Int
    @JvmStatic external fun wgGetSocketV6(handle: Int): Int
    @JvmStatic external fun wgGetConfig(handle: Int): String?
    @JvmStatic external fun wgGeneratePrivateKey(): String?

    /** Null when [privateKey] is not a base64 32-byte key. */
    @JvmStatic external fun wgPublicKey(privateKey: String): String?
}
