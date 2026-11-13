package com.example.pathfinder_vpn.feature.wizard

import com.example.pathfinder_vpn.core.model.ProtocolSettings.SslVpn
import com.example.pathfinder_vpn.core.model.ProtocolSettings.SslVpn.Flavor
import com.example.pathfinder_vpn.core.model.SecretRef
import com.example.pathfinder_vpn.core.model.ServerCertPin
import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.util.Base64

val Flavor.label: String
    get() = when (this) {
        Flavor.ANYCONNECT -> "Cisco AnyConnect / ocserv"
        Flavor.FORTINET -> "Fortinet FortiGate"
        Flavor.GLOBALPROTECT -> "Palo Alto GlobalProtect"
        Flavor.PULSE -> "Pulse / Ivanti Connect Secure"
        Flavor.F5 -> "F5 BIG-IP"
        Flavor.ARRAY -> "Array Networks"
    }

/** What the group field means for each server type. */
val Flavor.groupLabel: String
    get() = when (this) {
        Flavor.GLOBALPROTECT -> "Gateway (optional)"
        Flavor.PULSE, Flavor.FORTINET -> "Realm (optional)"
        else -> "Group (optional)"
    }

/** The manual SSL VPN form. */
data class SslVpnForm(
    val flavor: Flavor = Flavor.ANYCONNECT,
    val server: String = "",
    val group: String = "",
    val username: String = "",
    val password: String = "",
    val serverCertPin: String = "",
    /** A client certificate with its key (PKCS#12), from a file or the profile being edited. */
    val pkcs12: ByteArray? = null,
    val pkcs12Name: String = "",
    val pkcs12Password: String = "",
) {
    /** Why Next is not possible yet, or null. */
    val missing: String?
        get() = when {
            server.isBlank() -> "Enter the server"
            server.trim().any { it.isWhitespace() } -> "The server must be a host name or a URL, without spaces"
            username.isBlank() && password.isNotEmpty() -> "Enter the username for this password"
            pkcs12 != null && !opensPkcs12(pkcs12, pkcs12Password) -> "The certificate password does not open $pkcs12Name"
            serverCertPin.isNotBlank() && !ServerCertPin.isValid(serverCertPin.trim()) ->
                "The certificate pin must be a complete fingerprint, e.g. pin-sha256:… as OpenConnect shows it"
            else -> null
        }

    /** A name from the host, e.g. "vpn.example.com". */
    val suggestedName: String
        get() = server.trim().substringAfter("://").substringBefore('/').substringBefore(':').ifEmpty { server.trim() }

    /** [secret] stores a value in the secret store and returns its reference. */
    suspend fun toSettings(secret: suspend (String) -> SecretRef) = SslVpn(
        flavor = flavor,
        server = server.trim(),
        // Without them the server asks at each connection (or the sign-in is SSO or a certificate).
        usernameRef = username.trim().takeIf { it.isNotEmpty() }?.let { secret(it) },
        passwordRef = password.takeIf { it.isNotEmpty() && username.isNotBlank() }?.let { secret(it) },
        clientPkcs12Ref = pkcs12?.let { secret(Base64.getEncoder().encodeToString(it)) },
        clientPkcs12PasswordRef = pkcs12Password.takeIf { pkcs12 != null && it.isNotEmpty() }?.let { secret(it) },
        group = group.trim().ifEmpty { null },
        serverCertPin = serverCertPin.trim().ifEmpty { null },
    )
}

/** Whether [password] opens the PKCS#12 file (an empty password is tried as none). */
internal fun opensPkcs12(pkcs12: ByteArray, password: String): Boolean = runCatching {
    KeyStore.getInstance("PKCS12").load(ByteArrayInputStream(pkcs12), password.toCharArray())
}.isSuccess
