package com.example.pathfinder_vpn.feature.wizard

import com.example.pathfinder_vpn.config.parsers.SswanProfile
import com.example.pathfinder_vpn.core.model.CertRef
import com.example.pathfinder_vpn.core.model.NetworkOptions
import com.example.pathfinder_vpn.core.model.ProtocolSettings.Ikev2
import com.example.pathfinder_vpn.core.model.ProtocolSettings.Ikev2.Auth
import com.example.pathfinder_vpn.core.model.SecretRef
import com.example.pathfinder_vpn.core.model.SplitTunnel

enum class Ikev2AuthType(val label: String, val certificate: Boolean = false, val eap: Boolean = false) {
    EAP_MSCHAPV2("Username and password (EAP-MSCHAPv2)", eap = true),
    EAP_MD5("Username and password (EAP-MD5)", eap = true),
    PSK("Pre-shared key"),
    CERTIFICATE("Certificate", certificate = true),
    CERTIFICATE_EAP("Certificate, then username and password", certificate = true, eap = true),
    EAP_TLS("Certificate (EAP-TLS)", certificate = true),
}

/** The manual IKEv2 form; a `.sswan` import fills it in. */
data class Ikev2Form(
    val server: String = "",
    val port: String = "500",
    val remoteId: String = "",
    val localId: String = "",
    /** PEM of the CA (or server) certificate to trust; null = system and user-installed CAs. */
    val caPem: String? = null,
    val caLabel: String? = null,
    /** An AndroidCAStore alias from a provisioning file, kept when editing such a profile. */
    val keyChainCa: String? = null,
    val authType: Ikev2AuthType = Ikev2AuthType.EAP_MSCHAPV2,
    val username: String = "",
    val password: String = "",
    val psk: String = "",
    val certAlias: String? = null,
    val ikeProposal: String = "",
    val espProposal: String = "",
    val mobike: Boolean = true,
    val postQuantum: Ikev2.PostQuantum = Ikev2.PostQuantum.OFF,
    // From a .sswan profile
    val suggestedName: String? = null,
    val network: NetworkOptions = NetworkOptions(),
    val pkcs12: ByteArray? = null,
    val warnings: List<String> = emptyList(),
) {
    /** Why Next is not possible yet, or null. */
    val missing: String?
        get() = when {
            server.isBlank() -> "Enter the server"
            server.trim().any { it.isWhitespace() || it == '/' } -> "The server must be a host name or an IP address"
            port.toIntOrNull() !in 1..65535 -> "The port must be from 1 to 65535"
            authType == Ikev2AuthType.PSK && psk.isEmpty() -> "Enter the pre-shared key"
            authType.eap && username.isBlank() -> "Enter the username"
            authType.eap && password.isEmpty() -> "Enter the password"
            authType.certificate && certAlias == null -> "Choose the client certificate"
            else -> null
        }

    /** [secret] stores a value in the secret store and returns its reference. */
    suspend fun toSettings(secret: suspend (String) -> SecretRef): Ikev2 {
        val cert = certAlias?.let(::CertRef)
        val auth = when (authType) {
            Ikev2AuthType.PSK -> Auth.Psk(secret(psk))
            Ikev2AuthType.EAP_MSCHAPV2 -> Auth.EapMschapv2(username.trim(), secret(password))
            Ikev2AuthType.EAP_MD5 -> Auth.EapMd5(username.trim(), secret(password))
            Ikev2AuthType.CERTIFICATE -> Auth.Certificate(cert!!)
            Ikev2AuthType.CERTIFICATE_EAP -> Auth.CertificateAndEap(cert!!, username.trim(), secret(password))
            Ikev2AuthType.EAP_TLS -> Auth.EapTls(cert!!)
        }
        return Ikev2(
            server = server.trim(),
            port = port.toInt(),
            remoteId = remoteId.trim().ifEmpty { null },
            localId = localId.trim().ifEmpty { null },
            serverCa = caPem?.let(Ikev2.ServerCa::Pem) ?: keyChainCa?.let(Ikev2.ServerCa::KeyChainCa) ?: Ikev2.ServerCa.SystemStore,
            auth = auth,
            ikeProposal = ikeProposal.trim().ifEmpty { null },
            espProposal = espProposal.trim().ifEmpty { null },
            mobike = mobike,
            postQuantum = postQuantum,
        )
    }

    companion object {
        /** A saved profile, for editing; [secrets] holds the values of its secret references. */
        fun from(settings: Ikev2, network: NetworkOptions, caLabel: String?, secrets: Map<SecretRef, String>): Ikev2Form {
            val form = Ikev2Form(
                server = settings.server,
                port = settings.port.toString(),
                remoteId = settings.remoteId.orEmpty(),
                localId = settings.localId.orEmpty(),
                caPem = (settings.serverCa as? Ikev2.ServerCa.Pem)?.pem,
                caLabel = caLabel,
                keyChainCa = (settings.serverCa as? Ikev2.ServerCa.KeyChainCa)?.alias,
                ikeProposal = settings.ikeProposal.orEmpty(),
                espProposal = settings.espProposal.orEmpty(),
                mobike = settings.mobike,
                postQuantum = settings.postQuantum,
                network = network,
            )
            return when (val auth = settings.auth) {
                is Auth.Psk -> form.copy(authType = Ikev2AuthType.PSK, psk = secrets[auth.pskRef].orEmpty())
                is Auth.EapMschapv2 -> form.copy(authType = Ikev2AuthType.EAP_MSCHAPV2, username = auth.username, password = secrets[auth.passwordRef].orEmpty())
                is Auth.EapMd5 -> form.copy(authType = Ikev2AuthType.EAP_MD5, username = auth.username, password = secrets[auth.passwordRef].orEmpty())
                is Auth.Certificate -> form.copy(authType = Ikev2AuthType.CERTIFICATE, certAlias = auth.clientCert.keyChainAlias)
                is Auth.EapTls -> form.copy(authType = Ikev2AuthType.EAP_TLS, certAlias = auth.clientCert.keyChainAlias)
                is Auth.CertificateAndEap -> form.copy(
                    authType = Ikev2AuthType.CERTIFICATE_EAP,
                    certAlias = auth.clientCert.keyChainAlias,
                    username = auth.username,
                    password = secrets[auth.passwordRef].orEmpty(),
                )
            }
        }

        fun from(profile: SswanProfile, caLabel: String?): Ikev2Form {
            val split = SplitTunnel(
                appMode = when {
                    profile.apps.isNotEmpty() -> SplitTunnel.AppMode.INCLUDE_ONLY
                    profile.excludedApps.isNotEmpty() -> SplitTunnel.AppMode.EXCLUDE
                    else -> SplitTunnel.AppMode.ALL
                },
                packages = profile.apps.ifEmpty { profile.excludedApps },
                includedRoutes = profile.includedRoutes,
                excludedRoutes = profile.excludedRoutes,
            )
            val type = when (profile.type) {
                SswanProfile.Type.EAP -> Ikev2AuthType.EAP_MSCHAPV2
                SswanProfile.Type.CERTIFICATE -> Ikev2AuthType.CERTIFICATE
                SswanProfile.Type.CERTIFICATE_EAP -> Ikev2AuthType.CERTIFICATE_EAP
                SswanProfile.Type.EAP_TLS -> Ikev2AuthType.EAP_TLS
            }
            val eapNote = if (type.eap) listOf("The profile does not name the EAP method: EAP-MSCHAPv2 is chosen, change it if needed") else emptyList()
            return Ikev2Form(
                server = profile.server,
                port = profile.port.toString(),
                remoteId = profile.remoteId.orEmpty(),
                localId = profile.localId.orEmpty(),
                caPem = profile.caPem,
                caLabel = caLabel,
                authType = type,
                username = profile.username.orEmpty(),
                password = profile.password.orEmpty(),
                ikeProposal = profile.ikeProposal.orEmpty(),
                espProposal = profile.espProposal.orEmpty(),
                suggestedName = profile.name,
                network = NetworkOptions(dnsServers = profile.dnsServers, mtu = profile.mtu, splitTunnel = split),
                pkcs12 = profile.pkcs12,
                warnings = profile.warnings + eapNote,
            )
        }
    }
}
