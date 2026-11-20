package com.example.pathfinder_vpn.tunnel.transport

import android.util.Base64
import java.security.KeyStore
import java.security.cert.X509Certificate

/** System and user CAs (AndroidCAStore) as PEM, so Go trusts what Android trusts. */
internal object TrustBundle {
    fun pem(): String {
        val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        return store.aliases().toList()
            .mapNotNull { store.getCertificate(it) as? X509Certificate }
            .joinToString("") { cert ->
                "-----BEGIN CERTIFICATE-----\n" + Base64.encodeToString(cert.encoded, Base64.DEFAULT) + "-----END CERTIFICATE-----\n"
            }
    }
}
