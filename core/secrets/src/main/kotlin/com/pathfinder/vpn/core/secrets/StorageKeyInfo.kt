package com.pathfinder.vpn.core.secrets

import android.security.keystore.KeyInfo
import java.security.KeyStore
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

/** Read metadata for the existing storage key without generating, exporting or changing a key. */
fun storageKeyInfo(): KeyInfo? {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    if (!store.containsAlias(KEY_ALIAS)) return null
    val key = checkNotNull(store.getKey(KEY_ALIAS, null) as? SecretKey)
    return SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore")
        .getKeySpec(key, KeyInfo::class.java) as KeyInfo
}
