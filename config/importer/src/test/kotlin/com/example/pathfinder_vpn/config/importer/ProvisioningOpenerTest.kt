package com.example.pathfinder_vpn.config.importer

import com.example.pathfinder_vpn.config.format.ProvisioningCrypto
import com.example.pathfinder_vpn.config.format.ProvisioningKeys
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProvisioningOpenerTest {
    private val plain = """{"format":"vpn-provisioning","version":1,"encryption":{"alg":"none"},"payload":{"profiles":[]}}"""
    private val pair = ProvisioningKeys.generate()
    private val sealed = ProvisioningKeys.encrypt(plain, ProvisioningKeys.publicKey(pair.publicPem)!!).toByteArray()

    private fun opener(keys: String? = null, require: Boolean = false) = ProvisioningOpener(
        object : EncryptionPolicy {
            override val decryptionKeys = keys
            override val requireEncryption = require
        },
    )

    @Test
    fun `clear text passes unless the policy requires encryption`() {
        assertTrue(opener().open(plain.toByteArray()) is OpenedFile.Clear)
        val refused = opener(require = true).open(plain.toByteArray()) as OpenedFile.Refused
        assertEquals(ProvisioningOpener.NOT_ENCRYPTED, refused.reason)
    }

    @Test
    fun `a file for the organization key opens with it, also when encryption is required`() {
        val opened = opener(pair.privatePem, require = true).open(sealed) as OpenedFile.Clear
        assertEquals("none", ProvisioningCrypto.algorithm(opened.bytes.decodeToString()))
    }

    @Test
    fun `without the key the file waits, with another key it is refused`() {
        assertTrue((opener().open(sealed) as OpenedFile.Refused).later)
        val wrong = opener(ProvisioningKeys.generate().privatePem).open(sealed) as OpenedFile.Refused
        assertFalse(wrong.later)
        val broken = opener("not a key").open(sealed) as OpenedFile.Refused
        assertTrue("provisioning_decryption_key" in broken.reason, broken.reason)
    }

    @Test
    fun `a password file asks for the password, also when encryption is required`() {
        val locked = ProvisioningCrypto.encrypt(plain, "password1".toCharArray(), iterations = ProvisioningCrypto.ITERATIONS.first)
        assertEquals(OpenedFile.NeedsPassword, opener(require = true).open(locked.toByteArray()))
    }
}
