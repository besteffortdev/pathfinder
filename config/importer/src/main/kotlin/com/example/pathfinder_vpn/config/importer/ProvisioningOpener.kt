package com.example.pathfinder_vpn.config.importer

import com.example.pathfinder_vpn.config.format.ProvisioningCrypto
import com.example.pathfinder_vpn.config.format.ProvisioningException
import com.example.pathfinder_vpn.config.format.ProvisioningKeys
import javax.inject.Inject
import javax.inject.Singleton

/** The managed provisioning_decryption_key and provisioning_require_encryption, bound by config/managed. */
interface EncryptionPolicy {
    /** PEM X25519 private keys, or null when the MDM set none. */
    val decryptionKeys: String?
    val requireEncryption: Boolean
}

/** A file read from the folder or picked by the user, before parsing. */
sealed interface OpenedFile {
    /** Ready for [ImportPipeline.import]: clear text, or decrypted with the organization's key. */
    class Clear(val bytes: ByteArray) : OpenedFile

    /** Encrypted with a password the user has to type. */
    data object NeedsPassword : OpenedFile

    /** Not importable. [later]: encrypted for an organization key this device doesn't have yet. */
    class Refused(val reason: String, val later: Boolean = false) : OpenedFile
}

/** Opens files encrypted for the organization's key and refuses clear text when the policy says so. */
@Singleton
class ProvisioningOpener @Inject constructor(private val policy: EncryptionPolicy) {
    fun open(bytes: ByteArray): OpenedFile {
        val text = bytes.decodeToString()
        return when (ProvisioningCrypto.algorithm(text)) {
            ProvisioningCrypto.ALG -> OpenedFile.NeedsPassword
            ProvisioningKeys.ALG -> {
                val configured = policy.decryptionKeys
                val keys = configured?.let(ProvisioningKeys::privateKeys)
                when {
                    configured == null -> OpenedFile.Refused(
                        "The file is encrypted for your organization's key, and this device has none yet (provisioning_decryption_key)",
                        later = true,
                    )
                    keys == null -> OpenedFile.Refused("provisioning_decryption_key is not a valid X25519 private key, so the file can't be opened")
                    else -> try {
                        OpenedFile.Clear(ProvisioningKeys.decrypt(text, keys).toByteArray())
                    } catch (e: ProvisioningException) {
                        OpenedFile.Refused(e.message ?: "The file could not be decrypted")
                    }
                }
            }
            // Not a provisioning file or an unknown alg: the parser says why.
            "none" -> if (policy.requireEncryption) OpenedFile.Refused(NOT_ENCRYPTED) else OpenedFile.Clear(bytes)
            else -> OpenedFile.Clear(bytes)
        }
    }

    companion object {
        const val NOT_ENCRYPTED = "Not encrypted: your organization only accepts encrypted provisioning files"
    }
}
