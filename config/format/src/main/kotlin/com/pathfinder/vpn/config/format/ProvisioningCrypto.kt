/*
 * Password-protected provisioning files (design section 5.1, Phase 10).
 *
 * `encryption` is `{"alg": "PBKDF2-SHA256-AES256GCM", "iterations": n, "salt": b64, "nonce": b64}`
 * and `payload` is the Base64 AES-256-GCM ciphertext (tag appended) of the payload JSON in UTF-8.
 * The key is PBKDF2-HMAC-SHA256(password, salt, iterations, 256 bits). The additional data is
 * `vpn-provisioning:1:PBKDF2-SHA256-AES256GCM:<iterations>:<salt>`, so the parameters can't be
 * swapped without failing the tag.
 */
package com.pathfinder.vpn.config.format

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The file is encrypted and [ProvisioningCrypto.decrypt] needs the right password. */
class ProvisioningPasswordException(message: String, val wrongPassword: Boolean) : Exception(message)

/** Password-protected provisioning files: PBKDF2-HMAC-SHA256 + AES-256-GCM (format in the file header). */
object ProvisioningCrypto {
    const val ALG = "PBKDF2-SHA256-AES256GCM"
    const val DEFAULT_ITERATIONS = 600_000

    /** Fewer is too weak; more lets a hostile file stall the device. */
    val ITERATIONS = 100_000..10_000_000

    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    internal val json = Json {
        prettyPrint = true
        explicitNulls = false
    }

    /** encryption.alg of [text], or null when it is not a provisioning file. */
    fun algorithm(text: String): String? = runCatching { envelope(text).encryption.alg }.getOrNull()

    /** True when [text] is a provisioning file whose payload needs a password. */
    fun isEncrypted(text: String): Boolean = runCatching { envelope(text).encryption.alg == ALG }.getOrDefault(false)

    /** [plain] (a clear-text provisioning file) with its payload encrypted under [password]. */
    fun encrypt(plain: String, password: CharArray, iterations: Int = DEFAULT_ITERATIONS, random: SecureRandom = SecureRandom()): String {
        require(iterations in ITERATIONS) { "iterations must be in $ITERATIONS" }
        require(password.isNotEmpty()) { "The password is empty" }
        val envelope = envelope(plain)
        if (envelope.encryption.alg != "none") throw ProvisioningException("The file is already encrypted")
        val payload = envelope.payload as? JsonObject ?: throw ProvisioningException("'payload' must be a JSON object")
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val saltText = b64(salt)
        val sealed = cipher(Cipher.ENCRYPT_MODE, password, salt, nonce, iterations, saltText)
            .doFinal(json.encodeToString(JsonObject.serializer(), payload).toByteArray())
        val out = EnvelopeDto(
            format = envelope.format,
            version = envelope.version,
            encryption = EncryptionDto(ALG, iterations = iterations, salt = saltText, nonce = b64(nonce)),
            payload = JsonPrimitive(b64(sealed)),
            signature = envelope.signature,
        )
        return json.encodeToString(EnvelopeDto.serializer(), out) + "\n"
    }

    /** The clear-text file inside [text]. Fails with [ProvisioningPasswordException] on a wrong password. */
    fun decrypt(text: String, password: CharArray): String {
        val envelope = envelope(text)
        val enc = envelope.encryption
        if (enc.alg != ALG) throw ProvisioningException("The file is not encrypted with a password")
        val iterations = enc.iterations ?: throw ProvisioningException("encryption.iterations is missing")
        if (iterations !in ITERATIONS) throw ProvisioningException("encryption.iterations must be from ${ITERATIONS.first} to ${ITERATIONS.last}")
        val salt = decode(enc.salt, "encryption.salt").also { if (it.size < SALT_BYTES) throw ProvisioningException("encryption.salt is too short") }
        val nonce = decode(enc.nonce, "encryption.nonce").also { if (it.size != NONCE_BYTES) throw ProvisioningException("encryption.nonce must be 12 bytes") }
        val sealed = decode((envelope.payload as? JsonPrimitive)?.takeIf { it.isString }?.content, "payload")
        val clear = try {
            cipher(Cipher.DECRYPT_MODE, password, salt, nonce, iterations, enc.salt!!).doFinal(sealed)
        } catch (e: AEADBadTagException) {
            throw ProvisioningPasswordException("Wrong password, or the file was changed after it was encrypted", wrongPassword = true)
        }
        val payload = try {
            json.parseToJsonElement(clear.decodeToString()) as? JsonObject
        } catch (e: IllegalArgumentException) {
            null
        } ?: throw ProvisioningException("The decrypted payload is not a JSON object")
        val out = EnvelopeDto(envelope.format, envelope.version, EncryptionDto("none"), payload, envelope.signature)
        return json.encodeToString(EnvelopeDto.serializer(), out) + "\n"
    }

    private fun cipher(mode: Int, password: CharArray, salt: ByteArray, nonce: ByteArray, iterations: Int, saltText: String): Cipher {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        val key = try {
            SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(TAG_BITS, nonce))
            updateAAD("${ProvisioningParser.FORMAT}:${ProvisioningParser.VERSION}:$ALG:$iterations:$saltText".toByteArray())
        }
    }

    internal fun envelope(text: String): EnvelopeDto {
        val root = try {
            json.parseToJsonElement(text.removePrefix("﻿"))
        } catch (e: IllegalArgumentException) {
            throw ProvisioningException("Not valid JSON: ${e.message.orEmpty().lineSequence().first()}")
        }
        return try {
            json.decodeFromJsonElement(EnvelopeDto.serializer(), root)
        } catch (e: IllegalArgumentException) {
            throw ProvisioningException("Not a provisioning file: ${e.message.orEmpty().lineSequence().first()}")
        }
    }

    private fun decode(value: String?, what: String): ByteArray =
        value?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() } ?: throw ProvisioningException("$what is not Base64")

    private fun b64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)
}
