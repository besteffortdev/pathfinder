package com.example.pathfinder_vpn.tunnel.api

/** Curve25519 helpers for the wizard, implemented by the WireGuard engine module. Keys are base64. */
interface WireGuardKeys {
    fun generatePrivateKey(): String

    /** Null when [privateKey] is not a valid key. */
    fun publicKey(privateKey: String): String?
}
