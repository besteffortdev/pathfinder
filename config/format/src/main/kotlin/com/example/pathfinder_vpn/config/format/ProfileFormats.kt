package com.example.pathfinder_vpn.config.format

import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.SecretRef
import com.example.pathfinder_vpn.core.model.SplitTunnel
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** The files one profile can be shared as, from Home's row menu. */
enum class ProfileFormat(val label: String, val extension: String, val mimeType: String) {
    WIREGUARD_CONF("WireGuard file (.conf)", "conf", "application/octet-stream"),
    WIREGUARD_QR("QR code for the WireGuard app", "", ""),
    OVPN("OpenVPN file (.ovpn)", "ovpn", "application/x-openvpn-profile"),
    SSWAN("strongSwan file (.sswan)", "sswan", "application/vnd.strongswan.profile"),
    VPNCONF("Pathfinder file (.vpnconf.json)", "vpnconf.json", "application/json"),
}

/** One profile written out; [notes] lists what the format could not carry. */
data class ProfileExport(val text: String, val fileName: String, val notes: List<String>)

/**
 * Writes a single profile in its protocol's own format, the reverse of the wizard's imports, so
 * other apps (and Pathfinder on another device) can read it. Secrets are written in the clear.
 */
object ProfileFormats {
    /** What [profile] can be exported as; locked profiles belong to the organization and can't. */
    fun available(profile: Profile): List<ProfileFormat> {
        if (profile.locked) return emptyList()
        val native = when (val s = profile.settings) {
            is ProtocolSettings.WireGuard -> listOf(ProfileFormat.WIREGUARD_QR, ProfileFormat.WIREGUARD_CONF)
            is ProtocolSettings.OpenVpn -> listOf(ProfileFormat.OVPN)
            // The strongSwan app has no pre-shared keys.
            is ProtocolSettings.Ikev2 -> if (s.auth is ProtocolSettings.Ikev2.Auth.Psk) emptyList() else listOf(ProfileFormat.SSWAN)
            is ProtocolSettings.SslVpn -> emptyList()
            is ProtocolSettings.Netbird, is ProtocolSettings.Tailscale, is ProtocolSettings.Zerotier -> emptyList()
        }
        return native + ProfileFormat.VPNCONF
    }

    /** Whether [format] can leave the user name and password out (the others always carry every secret). */
    fun hasOptionalCredentials(profile: Profile, format: ProfileFormat): Boolean = when (format) {
        ProfileFormat.OVPN -> (profile.settings as? ProtocolSettings.OpenVpn)?.usernameRef != null
        ProfileFormat.SSWAN -> (profile.settings as? ProtocolSettings.Ikev2)?.username() != null
        else -> false
    }

    /** [secret] returns a stored secret's value; [credentials] adds the user name and password where optional. */
    fun write(profile: Profile, format: ProfileFormat, credentials: Boolean, secret: (SecretRef) -> String?): ProfileExport {
        require(format in available(profile)) { "${profile.name} can't be exported as ${format.label}" }
        val base = fileBase(profile.name)
        return when (format) {
            ProfileFormat.WIREGUARD_CONF, ProfileFormat.WIREGUARD_QR -> wireGuard(profile, secret).let {
                // The WireGuard app derives the tunnel name from the file name: at most 15 characters.
                ProfileExport(it.first, "${base.take(15)}.conf", it.second)
            }
            ProfileFormat.OVPN -> ovpn(profile, credentials, secret).let { ProfileExport(it.first, "$base.ovpn", it.second) }
            ProfileFormat.SSWAN -> sswan(profile, credentials, secret).let { ProfileExport(it.first, "$base.sswan", it.second) }
            ProfileFormat.VPNCONF -> ProvisioningWriter.write(ExportContent(listOf(profile)), secret).let {
                ProfileExport(it.text, "$base.vpnconf.json", it.notes)
            }
        }
    }

    private fun wireGuard(profile: Profile, secret: (SecretRef) -> String?): Pair<String, List<String>> {
        val s = profile.settings as ProtocolSettings.WireGuard
        val network = profile.network
        val notes = mutableListOf<String>()
        val text = buildString {
            appendLine("[Interface]")
            appendLine("PrivateKey = ${secret(s.privateKeyRef) ?: error("The private key is missing")}")
            appendLine("Address = ${s.addresses.joinToString(", ")}")
            (network.dnsServers + network.searchDomains).takeIf { it.isNotEmpty() }?.let { appendLine("DNS = ${it.joinToString(", ")}") }
            network.mtu?.let { appendLine("MTU = $it") }
            s.listenPort?.let { appendLine("ListenPort = $it") }
            // The official WireGuard app's per-app keys.
            val split = network.splitTunnel
            when (split.appMode) {
                SplitTunnel.AppMode.ALL -> Unit
                SplitTunnel.AppMode.INCLUDE_ONLY -> appendLine("IncludedApplications = ${split.packages.joinToString(", ")}")
                SplitTunnel.AppMode.EXCLUDE -> appendLine("ExcludedApplications = ${split.packages.joinToString(", ")}")
            }
            s.peers.forEach { peer ->
                appendLine()
                appendLine("[Peer]")
                appendLine("PublicKey = ${peer.publicKey}")
                peer.presharedKeyRef?.let { appendLine("PresharedKey = ${secret(it) ?: error("A preshared key is missing")}") }
                appendLine("AllowedIPs = ${peer.allowedIps.joinToString(", ")}")
                appendLine("Endpoint = ${peer.endpoint}")
                peer.persistentKeepalive?.let { appendLine("PersistentKeepalive = $it") }
            }
        }
        val split = network.splitTunnel
        if (split.includedRoutes.isNotEmpty() || split.excludedRoutes.isNotEmpty() || split.allowLan) {
            notes += "The address rules of split tunneling are not part of the WireGuard format; AllowedIPs decide what uses the tunnel"
        }
        return text to notes
    }

    private fun ovpn(profile: Profile, credentials: Boolean, secret: (SecretRef) -> String?): Pair<String, List<String>> {
        val s = profile.settings as ProtocolSettings.OpenVpn
        val notes = mutableListOf<String>()
        val text = buildString {
            append(s.ovpnConfig.trimEnd()).append('\n')
            s.keyMaterialRef?.let { append(secret(it) ?: error("The keys are missing")) }
            val user = s.usernameRef?.let(secret)
            if (credentials && user != null) {
                appendLine("<auth-user-pass>")
                appendLine(user)
                appendLine(s.passwordRef?.let(secret).orEmpty())
                appendLine("</auth-user-pass>")
            }
        }
        if (s.clientCert != null) notes += "The client certificate stays in this device's credential store: install it on the other device too"
        if (s.keyPasswordRef != null) notes += "The private key is encrypted: its passphrase is asked when connecting"
        if (s.usernameRef != null && !credentials) notes += "The user name and password are asked when connecting"
        return text to notes
    }

    private fun sswan(profile: Profile, credentials: Boolean, secret: (SecretRef) -> String?): Pair<String, List<String>> {
        val s = profile.settings as ProtocolSettings.Ikev2
        val auth = s.auth
        val notes = mutableListOf<String>()
        val type = when (auth) {
            is ProtocolSettings.Ikev2.Auth.EapMschapv2, is ProtocolSettings.Ikev2.Auth.EapMd5 -> "ikev2-eap"
            is ProtocolSettings.Ikev2.Auth.Certificate -> "ikev2-cert"
            is ProtocolSettings.Ikev2.Auth.CertificateAndEap -> "ikev2-cert-eap"
            is ProtocolSettings.Ikev2.Auth.EapTls -> "ikev2-eap-tls"
            is ProtocolSettings.Ikev2.Auth.Psk -> error("unreachable")
        }
        val split = profile.network.splitTunnel
        val json: JsonObject = buildJsonObject {
            put("uuid", UUID.nameUUIDFromBytes(profile.id.toByteArray()).toString())
            put("name", profile.name)
            put("type", type)
            putJsonObject("remote") {
                put("addr", s.server)
                if (s.port != 500) put("port", s.port)
                s.remoteId?.let { put("id", it) }
                (s.serverCa as? ProtocolSettings.Ikev2.ServerCa.Pem)?.pem?.let { put("cert", firstCertificateBase64(it)) }
            }
            val username = s.username()
            if (s.localId != null || (credentials && username != null)) {
                putJsonObject("local") {
                    s.localId?.let { put("id", it) }
                    if (credentials && username != null) {
                        put("eap_id", username)
                        // Pathfinder reads it back; the strongSwan app asks instead.
                        s.passwordRef()?.let(secret)?.let { put("shared_secret", it) }
                    }
                }
            }
            s.ikeProposal?.let { put("ike-proposal", it) }
            s.espProposal?.let { put("esp-proposal", it) }
            profile.network.mtu?.let { put("mtu", it) }
            if (profile.network.dnsServers.isNotEmpty()) putJsonArray("dns-servers") { profile.network.dnsServers.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
            if (split.includedRoutes.isNotEmpty() || split.excludedRoutes.isNotEmpty()) {
                putJsonObject("split-tunneling") {
                    if (split.includedRoutes.isNotEmpty()) put("subnets", split.includedRoutes.joinToString(" "))
                    if (split.excludedRoutes.isNotEmpty()) put("excluded", split.excludedRoutes.joinToString(" "))
                }
            }
            when (split.appMode) {
                SplitTunnel.AppMode.ALL -> Unit
                SplitTunnel.AppMode.INCLUDE_ONLY -> put("apps", split.packages.joinToString(" "))
                SplitTunnel.AppMode.EXCLUDE -> put("excluded-apps", split.packages.joinToString(" "))
            }
        }
        if (auth is ProtocolSettings.Ikev2.Auth.Certificate || auth is ProtocolSettings.Ikev2.Auth.CertificateAndEap || auth is ProtocolSettings.Ikev2.Auth.EapTls) {
            notes += "The client certificate stays in this device's credential store: install it on the other device too"
        }
        if (s.serverCa is ProtocolSettings.Ikev2.ServerCa.KeyChainCa) notes += "The server's CA certificate is installed on this device, not in the file"
        if (s.postQuantum != ProtocolSettings.Ikev2.PostQuantum.OFF && s.ikeProposal == null) {
            notes += "The post-quantum setting is not part of the strongSwan format"
        }
        return PRETTY.encodeToString(JsonObject.serializer(), json) + "\n" to notes
    }

    private fun ProtocolSettings.Ikev2.username(): String? = when (val auth = auth) {
        is ProtocolSettings.Ikev2.Auth.EapMschapv2 -> auth.username
        is ProtocolSettings.Ikev2.Auth.EapMd5 -> auth.username
        is ProtocolSettings.Ikev2.Auth.CertificateAndEap -> auth.username
        else -> null
    }

    private fun ProtocolSettings.Ikev2.passwordRef(): SecretRef? = when (val auth = auth) {
        is ProtocolSettings.Ikev2.Auth.EapMschapv2 -> auth.passwordRef
        is ProtocolSettings.Ikev2.Auth.EapMd5 -> auth.passwordRef
        is ProtocolSettings.Ikev2.Auth.CertificateAndEap -> auth.passwordRef
        else -> null
    }

    /** The .sswan format takes one certificate as base64 DER. */
    private fun firstCertificateBase64(pem: String): String =
        pem.substringAfter("-----BEGIN CERTIFICATE-----").substringBefore("-----END CERTIFICATE-----").filterNot { it.isWhitespace() }

    /** A file name from the profile name, without characters file systems refuse. */
    fun fileBase(name: String): String =
        name.replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-', '.').ifEmpty { "profile" }

    private val PRETTY = Json { prettyPrint = true }
}
