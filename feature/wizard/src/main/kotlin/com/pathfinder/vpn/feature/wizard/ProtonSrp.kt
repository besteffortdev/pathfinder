/*
 * Proton's SRP-6a sign-in as its clients do it, and the keys of a Proton VPN certificate.
 *
 * The SRP modulus comes as an OpenPGP cleartext-signed message from Proton's modulus key
 * (fingerprint 248097092B458509C508DAC0350585C4E9518F26, an Ed25519 key). A modulus not signed by
 * it is refused: a bad modulus would let whoever sent it attack the password offline.
 */
package com.pathfinder.vpn.feature.wizard

import com.google.crypto.tink.subtle.Ed25519Sign
import com.google.crypto.tink.subtle.Ed25519Verify
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import org.mindrot.jbcrypt.BCrypt

/**
 * Proton's SRP-6a (auth versions 3 and 4), written from the protocol as Proton's clients use it:
 * 2048-bit group, g = 2, numbers as 256-byte little-endian arrays, and an "expanded" SHA-512
 * (four SHA-512s of the input followed by 0, 1, 2, 3) as the hash.
 */
object ProtonSrp {
    const val BYTES = 256
    private val G = BigInteger.valueOf(2)

    class Proofs(val clientEphemeral: ByteArray, val clientProof: ByteArray, val expectedServerProof: ByteArray)

    fun expandHash(data: ByteArray): ByteArray {
        val out = ByteArray(4 * 64)
        for (i in 0..3) {
            val digest = MessageDigest.getInstance("SHA-512")
            digest.update(data)
            digest.update(i.toByte())
            digest.digest().copyInto(out, i * 64)
        }
        return out
    }

    /** bcrypt ($2y$, cost 10) of the password with the salt + "proton", then hashed with the modulus. */
    fun hashPassword(password: String, salt: ByteArray, modulus: ByteArray): ByteArray {
        val saltBytes = (salt + "proton".toByteArray()).copyOf(16)
        val hashed = bcrypt(password, bcryptBase64(saltBytes).take(22))
        return expandHash(hashed.toByteArray(Charsets.US_ASCII) + modulus)
    }

    /** jBCrypt only knows "$2a$", which computes the same as "$2y$" (the PHP name Proton uses). */
    fun bcrypt(password: String, encodedSalt: String): String =
        BCrypt.hashpw(password, "\$2a\$10\$$encodedSalt").replaceFirst("\$2a\$", "\$2y\$")

    /** Base64 with bcrypt's alphabet ("./A-Za-z0-9"). */
    fun bcryptBase64(bytes: ByteArray): String {
        val std = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val bcrypt = "./ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        return Base64.getEncoder().encodeToString(bytes).map { c -> std.indexOf(c).let { if (it < 0) c else bcrypt[it] } }.joinToString("")
    }

    /** The client's ephemeral and proof for [serverEphemeral] (little-endian) and the expected server proof; [secret] is for tests. */
    fun proofs(
        version: Int,
        password: String,
        salt: ByteArray,
        modulus: ByteArray,
        serverEphemeral: ByteArray,
        secret: BigInteger? = null,
    ): Proofs {
        require(version == 3 || version == 4) { "Proton auth version $version is not supported" }
        val n = fromLe(modulus)
        require(n.bitLength() == BYTES * 8) { "unexpected SRP modulus size" }
        val b = fromLe(serverEphemeral)
        require(b.mod(n).signum() != 0) { "invalid server ephemeral" }
        val k = fromLe(expandHash(toLe(G) + toLe(n)))
        val x = fromLe(hashPassword(password, salt, toLe(n)))
        val random = SecureRandom()
        while (true) {
            val a = secret ?: BigInteger(BYTES * 8, random)
            // As Proton's clients: not too small for g^a to wrap, and below N - 1.
            if (secret == null && (a <= BigInteger.valueOf(BYTES * 8L * 2) || a >= n - BigInteger.ONE)) continue
            val aPub = G.modPow(a, n)
            val u = fromLe(expandHash(toLe(aPub) + toLe(b)))
            if (u.signum() == 0) {
                require(secret == null) { "scrambling parameter is zero" }
                continue
            }
            val v = G.modPow(x, n)
            val s = (b - k * v).mod(n).modPow(a + u * x, n)
            val key = toLe(s)
            val m = expandHash(toLe(aPub) + toLe(b) + key)
            val serverProof = expandHash(toLe(aPub) + m + key)
            return Proofs(toLe(aPub), m, serverProof)
        }
    }

    fun fromLe(bytes: ByteArray) = BigInteger(1, bytes.reversedArray())

    fun toLe(value: BigInteger, size: Int = BYTES): ByteArray {
        val be = value.toByteArray().dropWhile { it == 0.toByte() }
        require(be.size <= size) { "number too large" }
        val out = ByteArray(size)
        be.reversed().forEachIndexed { i, byte -> out[i] = byte }
        return out
    }
}

/** Checks that the SRP modulus is signed by Proton's Ed25519 modulus key 248097092B458509C508DAC0350585C4E9518F26 (why: file header). */
object ProtonModulus {
    /** The key's Ed25519 public key, from its primary key packet. */
    val KEY: ByteArray = hex("16ead65d7c234de9aa8c3ec25e35d5c8a7f4a1fee7f42b662fcbfd7a79338201")

    /** The key packet (version 4, 2018-11-30, EdDSA, Ed25519 OID), for the fingerprint check in tests. */
    val KEY_PACKET: ByteArray = hex("045c01cb8316092b06010401da470f0101074016ead65d7c234de9aa8c3ec25e35d5c8a7f4a1fee7f42b662fcbfd7a79338201")

    private val KEY_ID = hex("350585c4e9518f26")

    /** The modulus bytes (little-endian) of a verified message; throws otherwise. */
    fun open(armored: String): ByteArray {
        val text = armored.replace("\r\n", "\n")
        val head = text.indexOf("-----BEGIN PGP SIGNED MESSAGE-----")
        val sigStart = text.indexOf("\n-----BEGIN PGP SIGNATURE-----")
        if (head < 0 || sigStart < 0) throw GeneralSecurityException("modulus is not a signed message")
        // Armor headers ("Hash: SHA256") end at the first empty line.
        val bodyStart = text.indexOf("\n\n", head)
        if (bodyStart < 0 || bodyStart > sigStart) throw GeneralSecurityException("modulus message has no body")
        val lines = text.substring(bodyStart + 2, sigStart).split("\n").map { if (it.startsWith("- ")) it.substring(2) else it }
        val signed = lines.joinToString("\r\n") { it.trimEnd(' ', '\t') }
        val endSig = text.indexOf("-----END PGP SIGNATURE-----", sigStart)
        if (endSig < 0 || text.substring(endSig + 27).isNotBlank()) throw GeneralSecurityException("data after the modulus signature")
        verify(signed.toByteArray(Charsets.UTF_8), dearmor(text.substring(sigStart + 1, endSig)))
        return Base64.getMimeDecoder().decode(signed.trim())
    }

    private fun dearmor(block: String): ByteArray {
        val lines = block.split("\n").drop(1) // "-----BEGIN PGP SIGNATURE-----"
        val data = lines.dropWhile { it.isNotBlank() }.drop(1).takeWhile { !it.startsWith("=") && !it.startsWith("-----") }
        return Base64.getDecoder().decode(data.joinToString("") { it.trim() })
    }

    private fun verify(signed: ByteArray, packet: ByteArray) {
        var pos = 0
        fun byte() = packet.getOrNull(pos++)?.toInt()?.and(0xff) ?: throw GeneralSecurityException("truncated signature")
        val tagByte = byte()
        if (tagByte and 0x80 == 0) throw GeneralSecurityException("not an OpenPGP packet")
        val length: Int
        if (tagByte and 0x40 != 0) {
            if (tagByte and 0x3f != 2) throw GeneralSecurityException("not a signature")
            val first = byte()
            length = when {
                first < 192 -> first
                first < 224 -> ((first - 192) shl 8) + byte() + 192
                first == 255 -> (byte() shl 24) or (byte() shl 16) or (byte() shl 8) or byte()
                else -> throw GeneralSecurityException("partial lengths are not supported")
            }
        } else {
            if ((tagByte shr 2) and 0x0f != 2) throw GeneralSecurityException("not a signature")
            length = when (tagByte and 3) {
                0 -> byte()
                1 -> (byte() shl 8) or byte()
                2 -> (byte() shl 24) or (byte() shl 16) or (byte() shl 8) or byte()
                else -> packet.size - pos
            }
        }
        val start = pos
        if (start + length > packet.size) throw GeneralSecurityException("truncated signature")
        if (byte() != 4) throw GeneralSecurityException("only version 4 signatures")
        val type = byte()
        val algorithm = byte()
        val hash = byte()
        if (type != 0x01 || algorithm != 22 || hash != 8) throw GeneralSecurityException("unexpected signature (type $type, algorithm $algorithm, hash $hash)")
        val hashedLength = (byte() shl 8) or byte()
        val hashed = packet.copyOfRange(pos, pos + hashedLength)
        pos += hashedLength
        val unhashedLength = (byte() shl 8) or byte()
        val unhashed = packet.copyOfRange(pos, pos + unhashedLength)
        pos += unhashedLength
        if (!issuedByKey(hashed) && !issuedByKey(unhashed)) throw GeneralSecurityException("modulus not signed by Proton's modulus key")
        val left16 = packet.copyOfRange(pos, pos + 2)
        pos += 2
        fun mpi(): ByteArray {
            val bits = (byte() shl 8) or byte()
            val bytes = packet.copyOfRange(pos, pos + (bits + 7) / 8)
            pos += bytes.size
            if (bytes.size > 32) throw GeneralSecurityException("bad signature value")
            return ByteArray(32 - bytes.size) + bytes
        }
        val signature = mpi() + mpi()
        val digest = MessageDigest.getInstance("SHA-256").apply {
            update(signed)
            update(packet, start, 6 + hashedLength)
            val trailerLength = 6 + hashedLength
            update(byteArrayOf(4, 0xff.toByte(), (trailerLength ushr 24).toByte(), (trailerLength ushr 16).toByte(), (trailerLength ushr 8).toByte(), trailerLength.toByte()))
        }.digest()
        if (!digest.copyOf(2).contentEquals(left16)) throw GeneralSecurityException("modulus signature does not match")
        Ed25519Verify(KEY).verify(signature, digest)
    }

    /** An issuer (16) or issuer fingerprint (33) subpacket naming the modulus key. */
    private fun issuedByKey(area: ByteArray): Boolean {
        var pos = 0
        while (pos < area.size) {
            val first = area[pos++].toInt() and 0xff
            val length = when {
                first < 192 -> first
                first < 255 -> if (pos < area.size) ((first - 192) shl 8) + (area[pos++].toInt() and 0xff) + 192 else return false
                else -> {
                    if (pos + 4 > area.size) return false
                    val value = ((area[pos].toInt() and 0xff) shl 24) or ((area[pos + 1].toInt() and 0xff) shl 16) or
                        ((area[pos + 2].toInt() and 0xff) shl 8) or (area[pos + 3].toInt() and 0xff)
                    pos += 4
                    value
                }
            }
            if (length <= 0 || pos + length > area.size) return false
            val type = area[pos].toInt() and 0x7f
            val data = area.copyOfRange(pos + 1, pos + length)
            if (type == 16 && data.contentEquals(KEY_ID)) return true
            if (type == 33 && data.size == 21 && data.copyOfRange(13, 21).contentEquals(KEY_ID)) return true
            pos += length
        }
        return false
    }

    private fun hex(text: String) = ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

/** A Proton certificate's Ed25519 key and the WireGuard X25519 key derived from the same seed (SHA-512, clamped). */
class ProtonKeys(private val seed: ByteArray) {
    val publicKey: ByteArray = Ed25519Sign.KeyPair.newKeyPairFromSeed(seed).publicKey

    /** SubjectPublicKeyInfo PEM, as the certificate request wants it. */
    val publicKeyPem: String
        get() = "-----BEGIN PUBLIC KEY-----\n" +
            Base64.getEncoder().encodeToString(ED25519_SPKI_PREFIX + publicKey) +
            "\n-----END PUBLIC KEY-----\n"

    val wireGuardPrivateKey: String
        get() {
            val key = MessageDigest.getInstance("SHA-512").digest(seed).copyOf(32)
            key[0] = (key[0].toInt() and 248).toByte()
            key[31] = ((key[31].toInt() and 127) or 64).toByte()
            return Base64.getEncoder().encodeToString(key)
        }

    companion object {
        private val ED25519_SPKI_PREFIX = byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00)

        fun generate() = ProtonKeys(ByteArray(32).also { SecureRandom().nextBytes(it) })
    }
}
