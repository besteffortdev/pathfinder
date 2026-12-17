package com.pathfinder.vpn.core.secrets

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.pathfinder.vpn.core.model.SecretRef
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Keys and passwords at rest. Profiles only ever hold the [SecretRef]. */
interface SecretStore {
    suspend fun put(value: String): SecretRef = SecretRef(UUID.randomUUID().toString()).also { put(it, value) }

    /** Stores [value] under a ref chosen by the caller (the importer picks refs before saving). */
    suspend fun put(ref: SecretRef, value: String)
    suspend fun get(ref: SecretRef): String?
    suspend fun delete(ref: SecretRef)
}

internal const val KEY_ALIAS = "pathfinder.secrets.v1"

/** One file per secret (12-byte IV + AES-256-GCM) under noBackupFilesDir, with a key that never leaves the Keystore. */
@Singleton
internal class KeystoreSecretStore @Inject constructor(@ApplicationContext context: Context) : SecretStore {
    private val dir = File(context.noBackupFilesDir, "secrets")

    override suspend fun put(ref: SecretRef, value: String) = withContext(Dispatchers.IO) {
        val file = requireNotNull(file(ref)) { "Invalid secret reference" }
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        dir.mkdirs()
        // Written aside and renamed, so a crash never leaves a truncated secret.
        val tmp = File(dir, "${file.name}.tmp")
        tmp.writeBytes(cipher.iv + cipher.doFinal(value.toByteArray()))
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw IOException("Could not store the secret")
        }
    }

    override suspend fun get(ref: SecretRef): String? = withContext(Dispatchers.IO) {
        val bytes = file(ref)?.takeIf { it.isFile }?.readBytes() ?: return@withContext null
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
        }
        String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES))
    }

    override suspend fun delete(ref: SecretRef) {
        withContext(Dispatchers.IO) { file(ref)?.delete() }
    }

    /** Refs come from stored profiles, later from provisioning files: never let one name a path. */
    private fun file(ref: SecretRef): File? = ref.id.takeIf(ID::matches)?.let { File(dir, it) }

    @Synchronized
    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec
            .Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        val ID = Regex("[A-Za-z0-9-]{1,64}")
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class SecretsModule {
    @Binds
    abstract fun secretStore(impl: KeystoreSecretStore): SecretStore
}
