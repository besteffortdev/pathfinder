package com.example.pathfinder_vpn.tunnel.openvpn

/**
 * The algorithm of a `>PK_SIGN` request, e.g. `RSA_PKCS1_PSS_PADDING,hashalg=SHA256,saltlen=digest,data=message`.
 *
 * We announce `management-external-key nopadding pkcs1 pss digest`, so for TLS OpenVPN sends the
 * message itself plus the hash (`data=message`), and the key signs with a standard algorithm such
 * as SHA256withRSA/PSS. That is what Android Keystore keys allow; MDM-enrolled keys often refuse
 * the raw operations (NONEwithRSA, RSA/ECB/NoPadding). OpenVPN never pads PSS itself: without
 * `pss`, TLS 1.3 with an RSA key fails before asking us.
 */
internal data class SignAlgorithm(
    /** RSA_PKCS1_PADDING, RSA_PKCS1_PSS_PADDING, RSA_NO_PADDING, ECDSA, ED25519 or ED448. */
    val padding: String,
    /** Normalised, e.g. SHA256; null when the data is already a digest. */
    val hash: String?,
    val saltLength: String?,
    /** True: [hash] must still be applied to the data. */
    val isMessage: Boolean,
) {
    /** The JCA signature for a message request, or an error saying why it cannot be signed. */
    fun messageSignature(): Result<String> {
        val digest = hash ?: return fail("no hash for the message")
        val bytes = DIGEST_BYTES[digest] ?: return fail("hash $digest is not supported")
        return when (padding) {
            "RSA_PKCS1_PADDING" -> Result.success("${digest}withRSA")
            "RSA_PKCS1_PSS_PADDING" -> {
                // Android Keystore only uses a salt as long as the digest (what TLS asks for).
                val salt = saltLength ?: "digest"
                if (salt != "digest" && salt.toIntOrNull() != bytes) fail("PSS salt length $salt is not supported")
                else Result.success("${digest}withRSA/PSS")
            }
            "ECDSA" -> Result.success("${digest}withECDSA")
            else -> fail("$padding signatures are not supported")
        }
    }

    private fun fail(why: String) = Result.failure<String>(IllegalArgumentException(why))

    companion object {
        /** Digest name -> length in bytes. */
        private val DIGEST_BYTES = mapOf("SHA1" to 20, "SHA224" to 28, "SHA256" to 32, "SHA384" to 48, "SHA512" to 64)

        fun parse(algorithm: String): SignAlgorithm {
            val parts = algorithm.split(',').map { it.trim() }
            val params = parts.drop(1).associate { it.substringBefore('=').lowercase() to it.substringAfter('=', "") }
            return SignAlgorithm(
                padding = parts.first().ifEmpty { "RSA_PKCS1_PADDING" },
                hash = params["hashalg"]?.let(::normaliseHash),
                saltLength = params["saltlen"],
                isMessage = params["data"] == "message",
            )
        }

        /** OpenSSL 3 says SHA2-256, older versions SHA256; Java wants SHA256 (or SHA1). */
        private fun normaliseHash(name: String): String =
            name.uppercase().replace("SHA2-", "SHA").replace("SHA-", "SHA")
    }
}
