package com.example.pathfinder_vpn.config.format

import com.example.pathfinder_vpn.core.model.ProfileSource
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.time.Instant
import java.util.Base64
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProvisioningTrustTest {
    private val file = """{"format":"vpn-provisioning","version":1}""".toByteArray()

    private fun keys(algorithm: String): KeyPair =
        KeyPairGenerator.getInstance(algorithm).apply { if (algorithm == "RSA") initialize(2048) }.generateKeyPair()

    private fun pem(keys: KeyPair) =
        "-----BEGIN PUBLIC KEY-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(keys.public.encoded) + "\n-----END PUBLIC KEY-----\n"

    private fun sign(keys: KeyPair, signer: String, bytes: ByteArray = file): ByteArray =
        Signature.getInstance(signer).run { initSign(keys.private); update(bytes); sign() }

    @Test
    fun `accepts what openssl dgst -sha256 -sign writes, in binary or Base64`() {
        listOf("EC" to "SHA256withECDSA", "RSA" to "SHA256withRSA", "Ed25519" to "Ed25519").forEach { (algorithm, signer) ->
            val pair = keys(algorithm)
            val key = ProvisioningSignature.publicKey(pem(pair)).also { assertNotNull(it, algorithm) }!!
            val signature = sign(pair, signer)
            assertTrue(ProvisioningSignature.verify(file, signature, key), algorithm)
            assertTrue(ProvisioningSignature.verify(file, Base64.getEncoder().encode(signature) + '\n'.code.toByte(), key), algorithm)
        }
    }

    @Test
    fun `refuses another file, another key or no signature`() {
        val pair = keys("EC")
        val key = ProvisioningSignature.publicKey(pem(pair))!!
        val signature = sign(pair, "SHA256withECDSA")
        assertFalse(ProvisioningSignature.verify(file + ' '.code.toByte(), signature, key))
        assertFalse(ProvisioningSignature.verify(file, signature, ProvisioningSignature.publicKey(pem(keys("EC")))!!))
        assertFalse(ProvisioningSignature.verify(file, ByteArray(0), key))
        assertFalse(ProvisioningSignature.verify(file, "garbage".toByteArray(), key))
    }

    @Test
    fun `only a PEM public key is a key`() {
        assertNull(ProvisioningSignature.publicKey(""))
        assertNull(ProvisioningSignature.publicKey("-----BEGIN PUBLIC KEY-----\nnot base64!\n-----END PUBLIC KEY-----"))
        assertNull(ProvisioningSignature.publicKey("-----BEGIN PUBLIC KEY-----\nAAAA\n-----END PUBLIC KEY-----"))
    }

    @Test
    fun `the summary lists every change a file makes`() {
        val parsed = ProvisioningParser.parse(
            """
            {"format":"vpn-provisioning","version":1,"encryption":{"alg":"none"},"payload":{"mode":"replace",
             "profiles":[{"id":"w","name":"Office","protocol":"wireguard","wireguard":{"privateKey":"AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=","addresses":["10.8.0.3/32"],
               "peers":[{"publicKey":"AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI=","endpoint":"vpn.example.com:51820","allowedIps":["0.0.0.0/0"]}]}}],
             "firewallRules":[],
             "dnsFilter":{"enabled":true,"mode":"upstream_filtering_dns","upstream":["https://dns.example/dns-query"]},
             "settings":{"defaultConnectTarget":"profile:w","killSwitch":false}}}
            """.trimIndent(),
            ProfileSource.FILE_IMPORT,
            Instant.EPOCH,
        ).getOrThrow()
        assertEquals(
            listOf(
                "Adds or updates 1 profile: Office (WireGuard)",
                "Removes profiles and groups from earlier files that this one doesn't list",
                "Makes Office the default connection",
                "Turns the kill switch off",
                "Sends all DNS lookups to https://dns.example/dns-query",
                "Replaces the firewall rules from files with 0 rules",
            ),
            ProvisioningSummary.describe(parsed),
        )
    }
}
