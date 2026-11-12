package com.example.pathfinder_vpn.core.model

/**
 * SSL VPN server certificate pins, in OpenConnect's formats: "pin-sha256:<base64>" (SHA-256 of
 * the public key, as OpenConnect prints it), "sha256:<hex>" or "sha1:<hex>" (public key), or a
 * bare SHA-1 of the certificate in hex. OpenConnect accepts any prefix of a fingerprint, so only
 * complete ones are valid here.
 */
object ServerCertPin {
    private val base64 = Regex("[A-Za-z0-9+/]{43}=")
    private val hex64 = Regex("[0-9a-fA-F]{64}")
    private val hex40 = Regex("[0-9a-fA-F]{40}")

    fun isValid(pin: String): Boolean = when {
        pin.startsWith("pin-sha256:") -> base64.matches(pin.removePrefix("pin-sha256:"))
        pin.startsWith("sha256:") -> hex64.matches(pin.removePrefix("sha256:"))
        pin.startsWith("sha1:") -> hex40.matches(pin.removePrefix("sha1:"))
        else -> hex40.matches(pin)
    }
}
