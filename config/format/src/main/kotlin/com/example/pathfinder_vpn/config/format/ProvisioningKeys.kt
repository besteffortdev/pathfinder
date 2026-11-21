package com.example.pathfinder_vpn.config.format

import com.google.crypto.tink.HybridDecrypt
import com.google.crypto.tink.HybridEncrypt
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.hybrid.HpkeParameters
import com.google.crypto.tink.hybrid.HpkePrivateKey
import com.google.crypto.tink.hybrid.HpkePublicKey
import com.google.crypto.tink.hybrid.HybridConfig
import com.google.crypto.tink.subtle.X25519
import com.google.crypto.tink.util.Bytes
import com.google.crypto.tink.util.SecretBytes
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Files encrypted for an organization key (design section 5.1, Phase 10): RFC 9180 HPKE base
 * mode, DHKEM(X25519, HKDF-SHA256), HKDF-SHA256, AES-256-GCM, through Tink.
 *
 * `encryption` is `{"alg": "HPKE-X25519-SHA256-AES256GCM", "kid": k, "enc": b64}` (`enc` = the
 * 32-byte encapsulated key) and `payload` the Base64 ciphertext of the payload JSON in UTF-8.
 * The HPKE info is `vpn-provisioning:1:HPKE-X25519-SHA256-AES256GCM:<kid>`, so the key id can't
 * be swapped. `kid` is the first 8 bytes of SHA-256(public key) in hex.
 *
 * Keys are PEM: the private key a PKCS#8 "PRIVATE KEY" and the public key an SPKI "PUBLIC KEY",
 * as `openssl genpkey -algorithm X25519` and `openssl pkey -pubout` write them. The MDM delivers
 * private keys (`provisioning_decryption_key`, several for rotation); anyone with the public key
 * can make files, so encryption hides a file's keys but doesn't prove who wrote it (signatures do).
 */
object ProvisioningKeys {
    const val ALG = "HPKE-X25519-SHA256-AES256GCM"
    private const val KEY_BYTES = 32

    // DER prefixes of an X25519 key (OID 1.3.101.110) followed by its 32 bytes.
    private val PKCS8_PREFIX = hex("302e020100300506032b656e04220420")
    private val SPKI_PREFIX = hex("302a300506032b656e032100")
    private val BLOCK = Regex("-----BEGIN ([A-Z ]+)-----([^-]*)-----END \\1-----")

    private val parameters by lazy {
        HybridConfig.register()
        HpkeParameters.builder()
            .setVariant(HpkeParameters.Variant.NO_PREFIX)
            .setKemId(HpkeParameters.KemId.DHKEM_X25519_HKDF_SHA256)
            .setKdfId(HpkeParameters.KdfId.HKDF_SHA256)
            .setAeadId(HpkeParameters.AeadId.AES_256_GCM)
            .build()
    }

    /** A private key and its public key, both PEM. */
    class KeyPair(val privatePem: String, val publicPem: String, val kid: String)

    fun generate(): KeyPair {
        val private = X25519.generatePrivateKey()
        val public = X25519.publicFromPrivate(private)
        return KeyPair(pem("PRIVATE KEY", PKCS8_PREFIX + private), pem("PUBLIC KEY", SPKI_PREFIX + public), kid(public))
    }

    /** Every private key in [text] (one or more PEM blocks), or null when one of them is not an X25519 key. */
    fun privateKeys(text: String): List<ByteArray>? {
        val blocks = BLOCK.findAll(text).toList()
        if (blocks.isEmpty()) return null
        return blocks.map { block ->
            if (block.groupValues[1] != "PRIVATE KEY") return null
            raw(block.groupValues[2], PKCS8_PREFIX) ?: return null
        }
    }

    /** The X25519 public key in a PEM "PUBLIC KEY" block, or null. */
    fun publicKey(pem: String): ByteArray? =
        BLOCK.find(pem)?.takeIf { it.groupValues[1] == "PUBLIC KEY" }?.let { raw(it.groupValues[2], SPKI_PREFIX) }

    fun publicOf(privateKey: ByteArray): ByteArray = X25519.publicFromPrivate(privateKey)

    fun kid(publicKey: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(publicKey).take(8).joinToString("") { "%02x".format(it) }

    fun isEncrypted(text: String): Boolean = ProvisioningCrypto.algorithm(text) == ALG

    /** [plain] (a clear-text provisioning file) with its payload encrypted for [publicKey]. */
    fun encrypt(plain: String, publicKey: ByteArray): String {
        val envelope = ProvisioningCrypto.envelope(plain)
        if (envelope.encryption.alg != "none") throw ProvisioningException("The file is already encrypted")
        val payload = envelope.payload as? JsonObject ?: throw ProvisioningException("'payload' must be a JSON object")
        val kid = kid(publicKey)
        val key = HpkePublicKey.create(parameters, Bytes.copyFrom(publicKey), null)
        val sealed = KeysetHandle.newBuilder().addEntry(KeysetHandle.importKey(key).withRandomId().makePrimary()).build()
            .getPrimitive(RegistryConfiguration.get(), HybridEncrypt::class.java)
            .encrypt(ProvisioningCrypto.json.encodeToString(JsonObject.serializer(), payload).toByteArray(), info(kid))
        val out = EnvelopeDto(
            format = envelope.format,
            version = envelope.version,
            encryption = EncryptionDto(ALG, kid = kid, enc = b64(sealed.copyOfRange(0, KEY_BYTES))),
            payload = JsonPrimitive(b64(sealed.copyOfRange(KEY_BYTES, sealed.size))),
            signature = envelope.signature,
        )
        return ProvisioningCrypto.json.encodeToString(EnvelopeDto.serializer(), out) + "\n"
    }

    /** The clear-text file inside [text], opened with whichever of [privateKeys] it was encrypted for. */
    fun decrypt(text: String, privateKeys: List<ByteArray>): String {
        val envelope = ProvisioningCrypto.envelope(text)
        val enc = envelope.encryption
        if (enc.alg != ALG) throw ProvisioningException("The file is not encrypted for an organization key")
        val encapsulated = decode(enc.enc, "encryption.enc").also { if (it.size != KEY_BYTES) throw ProvisioningException("encryption.enc must be 32 bytes") }
        val sealed = encapsulated + decode((envelope.payload as? JsonPrimitive)?.takeIf { it.isString }?.content, "payload")
        val kid = enc.kid.orEmpty()
        if (privateKeys.isEmpty()) {
            throw ProvisioningException("The file is encrypted for your organization's key ($kid), and this device has none: the MDM sets it in provisioning_decryption_key")
        }
        // The key the file names first; a file from another tool may name none.
        val ordered = privateKeys.sortedByDescending { kid(publicOf(it)) == kid }
        val clear = ordered.firstNotNullOfOrNull { private ->
            try {
                val public = HpkePublicKey.create(parameters, Bytes.copyFrom(publicOf(private)), null)
                val key = HpkePrivateKey.create(public, SecretBytes.copyFrom(private, InsecureSecretKeyAccess.get()))
                KeysetHandle.newBuilder().addEntry(KeysetHandle.importKey(key).withRandomId().makePrimary()).build()
                    .getPrimitive(RegistryConfiguration.get(), HybridDecrypt::class.java)
                    .decrypt(sealed, info(kid))
            } catch (e: GeneralSecurityException) {
                null
            }
        } ?: throw ProvisioningException(
            "The file is encrypted for another key ($kid) or was changed after it was encrypted; the keys available are " +
                privateKeys.joinToString(", ") { kid(publicOf(it)) },
        )
        val payload = try {
            ProvisioningCrypto.json.parseToJsonElement(clear.decodeToString()) as? JsonObject
        } catch (e: IllegalArgumentException) {
            null
        } ?: throw ProvisioningException("The decrypted payload is not a JSON object")
        val out = EnvelopeDto(envelope.format, envelope.version, EncryptionDto("none"), payload, envelope.signature)
        return ProvisioningCrypto.json.encodeToString(EnvelopeDto.serializer(), out) + "\n"
    }

    private fun info(kid: String) = "${ProvisioningParser.FORMAT}:${ProvisioningParser.VERSION}:$ALG:$kid".toByteArray()

    private fun raw(body: String, prefix: ByteArray): ByteArray? {
        val der = runCatching { Base64.getMimeDecoder().decode(body.trim()) }.getOrNull() ?: return null
        if (der.size != prefix.size + KEY_BYTES || !der.copyOfRange(0, prefix.size).contentEquals(prefix)) return null
        return der.copyOfRange(prefix.size, der.size)
    }

    private fun pem(type: String, der: ByteArray) =
        "-----BEGIN $type-----\n" + Base64.getEncoder().encodeToString(der) + "\n-----END $type-----\n"

    private fun decode(value: String?, what: String): ByteArray =
        value?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() } ?: throw ProvisioningException("$what is not Base64")

    private fun b64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)

    private fun hex(text: String) = ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
