package com.example.pathfinder_vpn.tunnel.tailscale

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Tailscale's state (node and machine keys, login profiles, prefs), which it reads and writes
 * through AppContext as text values. One file per key under noBackupFilesDir, AES-GCM with a
 * Keystore key, so a copy of the files is useless elsewhere. Values are cached after first use.
 */
internal class TailscaleStateStore(private val dir: File) {
    private val cache = HashMap<String, String>() // guarded by this

    @Synchronized
    fun read(key: String): String {
        cache[key]?.let { return it }
        val file = file(key)
        val value = if (file.isFile) decrypt(file.readBytes()) else ""
        cache[key] = value
        return value
    }

    @Synchronized
    fun write(key: String, value: String) {
        dir.mkdirs()
        val file = file(key)
        val tmp = File(dir, "${file.name}.tmp")
        tmp.writeBytes(encrypt(value))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
        cache[key] = value
    }

    /** The state keys Tailscale has written ("statestore-" values, without that prefix), as JSON. */
    @Synchronized
    fun stateKeysJson(): String {
        val keys = dir.listFiles().orEmpty()
            .filter { it.isFile && !it.name.endsWith(".tmp") }
            .mapNotNull { runCatching { unhex(it.name) }.getOrNull() }
            .filter { it.startsWith(STATE_PREFIX) }
            .map { it.removePrefix(STATE_PREFIX) }
            .sorted()
        return keys.joinToString(",", "[", "]") { "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" }
    }

    private fun file(key: String) = File(dir, hex(key))

    private fun encrypt(value: String): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return cipher.iv + cipher.doFinal(value.toByteArray())
    }

    private fun decrypt(data: ByteArray): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, IV_BYTES))
        return String(cipher.doFinal(data, IV_BYTES, data.size - IV_BYTES))
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val ALIAS = "pathfinder-tailscale-state"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val STATE_PREFIX = "statestore-"

        fun hex(text: String) = text.toByteArray().joinToString("") { "%02x".format(it) }
        fun unhex(name: String) = String(ByteArray(name.length / 2) { name.substring(it * 2, it * 2 + 2).toInt(16).toByte() })
    }
}
