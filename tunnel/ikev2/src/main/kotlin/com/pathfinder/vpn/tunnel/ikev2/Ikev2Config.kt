package com.pathfinder.vpn.tunnel.ikev2

import com.pathfinder.vpn.core.model.ProtocolSettings.Ikev2
import com.pathfinder.vpn.core.model.ProtocolSettings.Ikev2.Auth

/**
 * The settings string handed to libandroidbridge's `initiate()`: strongswan.conf syntax, read by
 * its android_service.c (our modified copy adds `ikev2-psk`, `eap_method`, `mobike` and `natt`).
 */
internal object Ikev2Config {
    const val DEFAULT_MTU = 1400

    /** [password] for the EAP methods, [psk] for a pre-shared key, both already read from secure storage. */
    /** [relayed]: [settings] point at a relay to the server's port 4500 (tunnel/transport). */
    /** [keMethod]: the IANA key exchange method the server chose last time, offered first. */
    fun build(settings: Ikev2, mtu: Int?, password: String?, psk: String?, relayed: Boolean = false, keMethod: Int? = null, strict: Boolean = false): String {
        val values = linkedMapOf<String, String?>(
            "global.language" to "en",
            "global.mtu" to (mtu ?: DEFAULT_MTU).toString(),
            "global.crl" to "1",
            "global.ocsp" to "1",
            "global.rsa_pss" to "0",
            "connection.type" to type(settings.auth),
            "connection.strict_proposals" to if (strict) "1" else null,
            "connection.server" to settings.server,
            "connection.port" to settings.port.toString(),
            "connection.local_id" to settings.localId?.takeIf { it.isNotBlank() },
            "connection.remote_id" to settings.remoteId?.takeIf { it.isNotBlank() },
            "connection.certreq" to if (settings.auth is Auth.Psk) "0" else "1",
            "connection.mobike" to if (settings.mobike) "1" else "0",
            "connection.natt" to if (relayed) "1" else null,
            "connection.ke_method" to keMethod?.takeIf { it in 1..0xFFFF }?.toString(),
            "connection.ike_proposal" to (settings.ikeProposal?.takeIf { it.isNotBlank() } ?: postQuantumProposals(settings.postQuantum)),
            "connection.esp_proposal" to settings.espProposal?.takeIf { it.isNotBlank() },
        )
        when (val auth = settings.auth) {
            is Auth.Psk -> values["connection.psk"] = psk ?: error("The pre-shared key is missing")
            is Auth.EapMschapv2 -> eap(values, auth.username, password, "mschapv2")
            is Auth.EapMd5 -> eap(values, auth.username, password, "md5")
            is Auth.CertificateAndEap -> eap(values, auth.username, password, null)
            is Auth.EapTls, is Auth.Certificate -> Unit
        }
        return write(values)
    }

    // Hybrid key exchange (RFC 9370): the classic exchange, then ML-KEM in IKE_INTERMEDIATE.
    // ML-KEM comes from the openssl plugin (OpenSSL 4 has it). 1024 is there for CNSA 2.0 servers.
    private const val CLASSIC_KE = "x25519-ecp384-ecp256-modp3072"
    private const val ML_KEM = "ke1_mlkem768-ke1_mlkem1024"
    private const val AEAD = "aes256gcm16-aes128gcm16-chacha20poly1305-prfsha384-prfsha256"
    private const val CBC = "aes256-aes128-sha384-sha256"

    /** The IKE proposals for [mode], comma separated for our android_service.c ("default" adds strongSwan's, `ke1_none` makes ML-KEM optional). */
    fun postQuantumProposals(mode: Ikev2.PostQuantum): String? = when (mode) {
        Ikev2.PostQuantum.OFF -> null
        Ikev2.PostQuantum.PREFER -> "$AEAD-$CLASSIC_KE-$ML_KEM-ke1_none,$CBC-$CLASSIC_KE-$ML_KEM-ke1_none,default"
        Ikev2.PostQuantum.REQUIRE -> "$AEAD-$CLASSIC_KE-$ML_KEM,$CBC-$CLASSIC_KE-$ML_KEM"
    }

    fun type(auth: Auth): String = when (auth) {
        is Auth.Psk -> "ikev2-psk"
        is Auth.EapMschapv2, is Auth.EapMd5 -> "ikev2-eap"
        is Auth.EapTls -> "ikev2-eap-tls"
        is Auth.Certificate -> "ikev2-cert"
        is Auth.CertificateAndEap -> "ikev2-cert-eap"
    }

    private fun eap(values: MutableMap<String, String?>, username: String, password: String?, method: String?) {
        values["connection.username"] = username
        values["connection.password"] = password ?: error("The password is missing")
        values["connection.eap_method"] = method
    }

    /** `section.key` entries as `section {` blocks of `key="value"` lines, like strongSwan's SettingsWriter. */
    fun write(values: Map<String, String?>): String = buildString {
        values.entries.filter { it.value != null }
            .groupBy({ it.key.substringBefore('.') }, { it.key.substringAfter('.') to it.value!! })
            .forEach { (section, entries) ->
                append(section).append(" {\n")
                entries.forEach { (key, value) -> append(key).append("=\"").append(escape(value)).append("\"\n") }
                append("}\n")
            }
    }

    private fun escape(value: String) = value.replace("\\", "\\\\").replace("\"", "\\\"")
}
