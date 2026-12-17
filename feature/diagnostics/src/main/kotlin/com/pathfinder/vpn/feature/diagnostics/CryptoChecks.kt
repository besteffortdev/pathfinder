package com.pathfinder.vpn.feature.diagnostics

import java.security.MessageDigest
import java.security.Provider
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Public, disposable test vectors only. These check JCA implementations, independent of the VPN engines. */
internal object CryptoChecks {
    enum class Result { MATCH, MISMATCH, UNAVAILABLE }
    data class Check(val algorithm: String, val provider: String?, val result: Result)

    fun run() = listOf(
        check("SHA-256", "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad") {
            val sha = MessageDigest.getInstance("SHA-256")
            val bytes = sha.digest("abc".toByteArray())
            sha.provider to bytes
        },
        // RFC 4231, test case 1.
        check("HMAC-SHA-256", "b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7") {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(ByteArray(20) { 0x0b }, "HmacSHA256"))
            mac.provider to mac.doFinal("Hi There".toByteArray())
        },
        // GCM test case 13. Empty AAD and plaintext, 256-bit zero key, 96-bit zero IV.
        check("AES-256-GCM", "530f8afbc74536b9a963b4f1c4cb738b") {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(ByteArray(32), "AES"), GCMParameterSpec(128, ByteArray(12)))
            cipher.provider to cipher.doFinal()
        },
    )

    @Suppress("DEPRECATION")
    internal fun providerLabel(provider: Provider) = "${provider.name} ${provider.version}"

    internal fun check(algorithm: String, expected: String, operation: () -> Pair<Provider, ByteArray>): Check = try {
        val (provider, bytes) = operation()
        val result = if (bytes.toHexString() == expected) Result.MATCH else Result.MISMATCH
        Check(algorithm, providerLabel(provider), result)
    } catch (_: Exception) {
        Check(algorithm, null, Result.UNAVAILABLE)
    }
}
