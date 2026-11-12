package com.example.pathfinder_vpn.tunnel.openvpn

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SignAlgorithmTest {
    @Test
    fun `TLS 1_3 RSA asks for PSS over the message`() {
        val a = SignAlgorithm.parse("RSA_PKCS1_PSS_PADDING,hashalg=SHA2-256,saltlen=digest,data=message")
        assertTrue(a.isMessage)
        assertEquals("SHA256", a.hash)
        assertEquals("SHA256withRSA/PSS", a.messageSignature().getOrThrow())
    }

    @Test
    fun `PKCS1 and ECDSA messages`() {
        assertEquals("SHA384withRSA", SignAlgorithm.parse("RSA_PKCS1_PADDING,hashalg=SHA384,data=message").messageSignature().getOrThrow())
        assertEquals("SHA256withECDSA", SignAlgorithm.parse("ECDSA,hashalg=SHA256,data=message").messageSignature().getOrThrow())
        assertEquals("SHA1withRSA", SignAlgorithm.parse("RSA_PKCS1_PADDING,hashalg=SHA-1,data=message").messageSignature().getOrThrow())
    }

    @Test
    fun `salt length must match the digest`() {
        assertEquals("SHA256withRSA/PSS", SignAlgorithm.parse("RSA_PKCS1_PSS_PADDING,hashalg=SHA256,saltlen=32,data=message").messageSignature().getOrThrow())
        assertTrue(SignAlgorithm.parse("RSA_PKCS1_PSS_PADDING,hashalg=SHA256,saltlen=max,data=message").messageSignature().isFailure)
    }

    @Test
    fun `unsupported requests fail`() {
        assertTrue(SignAlgorithm.parse("RSA_PKCS1_PADDING,hashalg=MD5-SHA1,data=message").messageSignature().isFailure)
        assertTrue(SignAlgorithm.parse("ED25519,data=message").messageSignature().isFailure)
    }

    @Test
    fun `digest requests keep the old form`() {
        val a = SignAlgorithm.parse("RSA_PKCS1_PADDING")
        assertFalse(a.isMessage)
        assertEquals("RSA_PKCS1_PADDING", a.padding)
        assertEquals("ECDSA", SignAlgorithm.parse("ECDSA").padding)
    }
}
