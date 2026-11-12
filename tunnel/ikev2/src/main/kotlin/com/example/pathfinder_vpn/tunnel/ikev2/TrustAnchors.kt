package com.example.pathfinder_vpn.tunnel.ikev2

import com.example.pathfinder_vpn.core.model.ProtocolSettings.Ikev2.ServerCa
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/** The CA certificates charon may verify the server against, DER-encoded. */
internal object TrustAnchors {
    fun load(ca: ServerCa): List<ByteArray> = when (ca) {
        // System CAs plus the ones the user or an admin installed (as strongSwan's app does).
        ServerCa.SystemStore -> caStore().let { store ->
            store.aliases().toList().mapNotNull { (store.getCertificate(it) as? X509Certificate)?.encoded }
        }
        is ServerCa.Pem -> parsePem(ca.pem).map { it.encoded }.ifEmpty { error("The server CA certificate is not valid PEM") }
        is ServerCa.KeyChainCa -> listOf(
            (caStore().getCertificate(ca.alias) as? X509Certificate)?.encoded
                ?: error("The CA certificate \"${ca.alias}\" is not installed"),
        )
    }

    fun parsePem(pem: String): List<X509Certificate> =
        CertificateFactory.getInstance("X.509").generateCertificates(pem.byteInputStream()).filterIsInstance<X509Certificate>()

    private fun caStore() = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
}
