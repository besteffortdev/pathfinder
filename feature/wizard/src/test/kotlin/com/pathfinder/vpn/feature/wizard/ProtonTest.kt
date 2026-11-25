package com.pathfinder.vpn.feature.wizard

import com.google.crypto.tink.subtle.X25519
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ProtonTest {
    init {
        TestStrings.install(R.string::class.java)
        java.util.Locale.setDefault(java.util.Locale.US) // country names
    }

    /** What vpn-api.proton.me/auth/info answered on 2026-11-24. */
    private val liveModulus = "-----BEGIN PGP SIGNED MESSAGE-----\nHash: SHA256\n\nu9fS5xHqRTNHqyWrIPaNK4+0ajXKQdHsTcPlyLbWhtIO8zPkNEpYYJKd/AcgMI8UhozS05MWd92cQgrps9owNv/Ul9tk8SmANAfMeyuGVwY8LphxkAW8SdcvjPGb2R2dkdyY/wvQ8osnCI2JZAusHM16dz1hXD9ua+I9yld+p8FO9j2xzLlWcgZcGtvYRf8Rbxr9w14GXSUhE1UszfrRgIy5zC1JOaBPmN6XPc+fxK7oeRTatSiZHE7oqZJA36aiCSEMvuXwW3J/8oyExWfj4R6xvtqhvs4c6aOr/3rBdJMKvqRXVVOglMB7EDM5919ks1vm3yzefiSsjQTTMj6h9A==\n-----BEGIN PGP SIGNATURE-----\nVersion: ProtonMail\nComment: https://protonmail.com\n\nwl4EARYIABAFAlwB1j8JEDUFhcTpUY8mAAA4BAEA08wdfrcCkjSHZ1r5hr85\nkFBSirnp4/ZnA1US0ZRPHeAA/2gY9Tsr6+cgG8FUBZS3gi7DlgjDau4XuhGf\nD5vwmOQL\n=FqTI\n-----END PGP SIGNATURE-----\n"

    /** go-srp's test modulus, signed by the same key. */
    private val goSrpModulus = """
        -----BEGIN PGP SIGNED MESSAGE-----
        Hash: SHA256

        W2z5HBi8RvsfYzZTS7qBaUxxPhsfHJFZpu3Kd6s1JafNrCCH9rfvPLrfuqocxWPgWDH2R8neK7PkNvjxto9TStuY5z7jAzWRvFWN9cQhAKkdWgy0JY6ywVn22+HFpF4cYesHrqFIKUPDMSSIlWjBVmEJZ/MusD44ZT29xcPrOqeZvwtCffKtGAIjLYPZIEbZKnDM1Dm3q2K/xS5h+xdhjnndhsrkwm9U9oyA2wxzSXFL+pdfj2fOdRwuR5nW0J2NFrq3kJjkRmpO/Genq1UW+TEknIWAb6VzJJJA244K/H8cnSx2+nSNZO3bbo6Ys228ruV9A8m6DhxmS+bihN3ttQ==
        -----BEGIN PGP SIGNATURE-----
        Version: ProtonMail
        Comment: https://protonmail.com

        wl4EARYIABAFAlwB1j0JEDUFhcTpUY8mAAD8CgEAnsFnF4cF0uSHKkXa1GIa
        GO86yMV4zDZEZcDSJo0fgr8A/AlupGN9EdHlsrZLmTA1vhIx+rOgxdEff28N
        kvNM7qIK
        =q6vu
        -----END PGP SIGNATURE-----
    """.trimIndent()

    @Test
    fun `the built-in key is Proton's modulus key`() {
        val digest = MessageDigest.getInstance("SHA-1")
        digest.update(byteArrayOf(0x99.toByte(), 0, ProtonModulus.KEY_PACKET.size.toByte()))
        digest.update(ProtonModulus.KEY_PACKET)
        assertEquals("248097092b458509c508dac0350585c4e9518f26", digest.digest().joinToString("") { "%02x".format(it) })
        assertArrayEquals(ProtonModulus.KEY, ProtonModulus.KEY_PACKET.copyOfRange(ProtonModulus.KEY_PACKET.size - 32, ProtonModulus.KEY_PACKET.size))
    }

    @Test
    fun `signed moduli open, tampered ones don't`() {
        assertEquals(256, ProtonModulus.open(liveModulus).size)
        assertEquals(
            "W2z5HBi8RvsfYzZTS7qBaUxxPhsfHJFZpu3Kd6s1JafNrCCH9rfvPLrfuqocxWPgWDH2R8neK7PkNvjxto9TStuY5z7jAzWRvFWN9cQhAKkdWgy0JY6ywVn22+HFpF4cYesHrqFIKUPDMSSIlWjBVmEJZ/MusD44ZT29xcPrOqeZvwtCffKtGAIjLYPZIEbZKnDM1Dm3q2K/xS5h+xdhjnndhsrkwm9U9oyA2wxzSXFL+pdfj2fOdRwuR5nW0J2NFrq3kJjkRmpO/Genq1UW+TEknIWAb6VzJJJA244K/H8cnSx2+nSNZO3bbo6Ys228ruV9A8m6DhxmS+bihN3ttQ==",
            Base64.getEncoder().encodeToString(ProtonModulus.open(goSrpModulus)),
        )
        // One changed character in the modulus, then in the signature (go-srp's own negative tests).
        assertThrows<GeneralSecurityException> { ProtonModulus.open(goSrpModulus.replace("W2z5HBi8", "W2z5HBi9")) }
        val sigAt = goSrpModulus.length - 100
        val badSignature = goSrpModulus.substring(0, sigAt) + "c" + goSrpModulus.substring(sigAt + 1)
        assertThrows<Exception> { ProtonModulus.open(badSignature) }
        assertThrows<GeneralSecurityException> { ProtonModulus.open(goSrpModulus + "data after modulus") }
    }

    @Test
    fun `bcrypt matches go-srp's $2y$ vectors`() {
        val vectors = mapOf(
            "PTTsDBs/mlLnSk6VmtFghe" to "\$2y\$10\$PTTsDBs/mlLnSk6VmtFgheNSiK/lSwtJsrBLLDK3kZYI7193nInqy",
            "4DZHd6WZX4fEaWKtCfYdde" to "\$2y\$10\$4DZHd6WZX4fEaWKtCfYddeZfcryISo9eEMgbA90O.Wnnz1s1VKmKC",
            "RpyeXO7K2eD3r/ZZ/B63V." to "\$2y\$10\$RpyeXO7K2eD3r/ZZ/B63V.Tya53OExbyO8LR7TB93KYP4PvC.EPMW",
            "/.3KXCwRnsrxURMGxN7.R." to "\$2y\$10\$/.3KXCwRnsrxURMGxN7.R.GLpVq0zyBbI9wgS0wB2U/g2btx1RYoy",
            "jjMNLFvjPepiyCfuKxYUcO" to "\$2y\$10\$jjMNLFvjPepiyCfuKxYUcOykUITQRwkNY1oY5ZgxCDIgj6lXypXx2",
        )
        vectors.forEach { (salt, hashed) -> assertEquals(hashed, ProtonSrp.bcrypt("test!!!", salt)) }
    }

    @Test
    fun `salt encoding uses bcrypt's alphabet`() {
        // "yKlc5/CvObfoiw==" + "proton", go-srp's test salt.
        val salt = Base64.getDecoder().decode("yKlc5/CvObfoiw==") + "proton".toByteArray()
        val encoded = ProtonSrp.bcryptBase64(salt).take(22)
        assertEquals(22, encoded.length)
        assertTrue(encoded.all { it == '.' || it == '/' || it.isLetterOrDigit() })
        assertEquals(Base64.getEncoder().encodeToString(salt).take(22).map { "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".indexOf(it) },
            encoded.map { "./ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789".indexOf(it) })
    }

    @Test
    fun `the client's proofs agree with an SRP server knowing the verifier`() {
        val modulus = ProtonModulus.open(liveModulus)
        val n = ProtonSrp.fromLe(modulus)
        val g = BigInteger.valueOf(2)
        val salt = ByteArray(10).also { SecureRandom().nextBytes(it) }
        val password = "correct horse battery staple ü"
        // Server side: verifier, ephemeral B = k·v + g^b.
        val x = ProtonSrp.fromLe(ProtonSrp.hashPassword(password, salt, modulus))
        val v = g.modPow(x, n)
        val k = ProtonSrp.fromLe(ProtonSrp.expandHash(ProtonSrp.toLe(g) + modulus))
        val b = BigInteger(2048, SecureRandom()).mod(n)
        val bPub = (k * v + g.modPow(b, n)).mod(n)

        val proofs = ProtonSrp.proofs(4, password, salt, modulus, ProtonSrp.toLe(bPub))

        val aPub = ProtonSrp.fromLe(proofs.clientEphemeral)
        val u = ProtonSrp.fromLe(ProtonSrp.expandHash(proofs.clientEphemeral + ProtonSrp.toLe(bPub)))
        val shared = ProtonSrp.toLe((aPub * v.modPow(u, n)).mod(n).modPow(b, n))
        assertArrayEquals(ProtonSrp.expandHash(proofs.clientEphemeral + ProtonSrp.toLe(bPub) + shared), proofs.clientProof)
        assertArrayEquals(ProtonSrp.expandHash(proofs.clientEphemeral + proofs.clientProof + shared), proofs.expectedServerProof)

        val wrong = ProtonSrp.proofs(4, "wrong", salt, modulus, ProtonSrp.toLe(bPub))
        assertTrue(!wrong.clientProof.contentEquals(ProtonSrp.expandHash(wrong.clientEphemeral + ProtonSrp.toLe(bPub) + shared)))
        assertThrows<IllegalArgumentException> { ProtonSrp.proofs(2, password, salt, modulus, ProtonSrp.toLe(bPub)) }
    }

    @Test
    fun `the WireGuard key is the X25519 twin of the certified Ed25519 key`() {
        val keys = ProtonKeys(ByteArray(32) { it.toByte() })
        val wgPublic = X25519.publicFromPrivate(Base64.getDecoder().decode(keys.wireGuardPrivateKey))
        // Birational map: u = (1 + y) / (1 - y) mod p.
        val p = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)
        val yBytes = keys.publicKey.reversedArray().also { it[0] = (it[0].toInt() and 0x7f).toByte() }
        val y = BigInteger(1, yBytes)
        val u = (BigInteger.ONE + y) * (BigInteger.ONE - y).mod(p).modInverse(p) % p
        assertArrayEquals(ProtonSrp.toLe(u, 32), wgPublic)
        assertTrue(keys.publicKeyPem.startsWith("-----BEGIN PUBLIC KEY-----\nMCowBQYDK2VwAyEA"))
    }

    @Test
    fun `logicals become a tree of online servers the plan includes`() {
        fun logical(name: String, country: String, city: String?, tier: Int, features: Int = 0, status: Int = 1, server: Int = 1) = """
            {"Name":"$name","EntryCountry":"CH","ExitCountry":"$country","City":${city?.let { "\"$it\"" } ?: "null"},"Tier":$tier,"Features":$features,"Status":$status,
             "Servers":[{"EntryIP":"10.0.0.${name.length}","X25519PublicKey":"KEY$name","Status":$server}]}
        """
        val json = """{"Code":1000,"LogicalServers":[
            ${logical("CA#10", "CA", "Montreal", 2)},
            ${logical("CA#2", "CA", "Montreal", 2, features = 4)},
            ${logical("CA-FREE#1", "CA", "Toronto", 0)},
            ${logical("CH-CA#1", "CA", "Montreal", 2, features = 1)},
            ${logical("UK#5", "UK", "London", 2)},
            ${logical("CA#3", "CA", "Montreal", 2, status = 0)},
            ${logical("CA#4", "CA", "Montreal", 2, server = 0)},
            ${logical("PM#1", "CA", "Montreal", 3)},
            ${logical("XX#1", "IS", null, 2)}
        ]}"""
        val plus = Proton.parseLogicals(json, maxTier = 2)
        assertEquals(listOf("Canada", "Iceland", "United Kingdom"), plus.map { it.name })
        val montreal = plus[0].cities.single { it.name == "Montreal" }
        assertEquals(listOf("CA#2", "CA#10", "CH-CA#1"), montreal.relays.map { it.name })
        assertEquals("P2P", montreal.relays[0].detail)
        assertEquals("Secure Core (CH)", montreal.relays[2].detail)
        assertEquals("Free", plus[0].cities.single { it.name == "Toronto" }.relays.single().detail)
        assertEquals("Iceland", plus[1].cities.single().name) // no city: the country
        assertEquals(listOf("CA-FREE#1"), Proton.parseLogicals(json, maxTier = 0).flatMap { it.relays }.map { it.name })
    }

    @Test
    fun `the generated conf goes through the WireGuard parser`() {
        val relay = ServerRelay("CA#2", "198.51.100.7", "ofyfRvMPB0PPIGGItNL+5tNdvTKXuWye5CfjPgPNvQ8=")
        val conf = com.pathfinder.vpn.config.parsers.WireGuardConfParser.parse(Proton.conf(relay, ProtonKeys(ByteArray(32)).wireGuardPrivateKey)).getOrThrow()
        assertEquals(listOf("10.2.0.2/32"), conf.addresses)
        assertEquals(listOf("10.2.0.1"), conf.dnsServers)
        assertEquals("198.51.100.7:51820", conf.peers.single().endpoint)
    }

    @Test
    fun `the app names itself in Proton's third-party format`() {
        val format = Regex("""^external-[a-z]+-[a-z_]+@\d+\.\d+\.\d+-(stable|beta|alpha)$""")
        assertEquals("external-vpn-pathfinder_vpn@1.21.0-stable", Proton.appVersion("1.21.0"))
        assertEquals("external-vpn-pathfinder_vpn@1.21.0-stable", Proton.appVersion("1.21.0-debug"))
        assertTrue(format.matches(Proton.appVersion(null)))
    }

    @Test
    fun `CAPTCHA messages give their token`() {
        assertEquals("abc:def", captchaToken("""{"type":"pm_captcha","token":"abc:def"}"""))
        assertEquals("t", captchaToken("""{"type":"HUMAN_VERIFICATION_SUCCESS","payload":{"token":"t","type":"captcha"}}"""))
        assertNull(captchaToken("""{"type":"pm_height","height":300}"""))
        assertNull(captchaToken("not json"))
    }
}
