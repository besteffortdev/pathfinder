package com.example.pathfinder_vpn.tunnel.wireguard

import com.example.pathfinder_vpn.tunnel.golib.GoLibrary

/**
 * wireguard-go in libgojni.so (`:tunnel:golib`, tunnel/golib/src/main/go/wireguard.go).
 * Its tun is the VpnService tun or, with the packet filter, a datagram socket (detected natively).
 */
internal object WgNative {
    fun load() = GoLibrary.load()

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
