package com.example.pathfinder_vpn.core.model

import java.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

enum class Protocol { WIREGUARD, OPENVPN, IKEV2, SSL_VPN, NETBIRD, TAILSCALE, ZEROTIER }

/** Display name. */
fun Protocol.label() = when (this) {
    Protocol.WIREGUARD -> "WireGuard"
    Protocol.OPENVPN -> "OpenVPN"
    Protocol.IKEV2 -> "IKEv2"
    Protocol.SSL_VPN -> "SSL VPN"
    Protocol.NETBIRD -> "NetBird"
    Protocol.TAILSCALE -> "Tailscale"
    Protocol.ZEROTIER -> "ZeroTier"
}

enum class ProfileSource { USER, FILE_IMPORT, MANAGED_CONFIG }

data class Profile(
    val id: String,
    val name: String,
    val protocol: Protocol,
    val source: ProfileSource,
    val locked: Boolean,            // admin-provisioned: user cannot edit/delete
    val network: NetworkOptions,
    val settings: ProtocolSettings,
    val updatedAt: Instant,
    val enabled: Boolean = true,    // a disabled profile is kept but never connects
)

@Serializable
data class NetworkOptions(
    val dnsServers: List<String> = emptyList(),
    val searchDomains: List<String> = emptyList(),
    val mtu: Int? = null,
    val splitTunnel: SplitTunnel = SplitTunnel(),
    /** Reach the server through a relay (WebSocket) instead of directly; null: directly. */
    val transport: Transport? = null,
)

@Serializable
data class SplitTunnel(
    val appMode: AppMode = AppMode.ALL,
    val packages: List<String> = emptyList(),
    val includedRoutes: List<String> = emptyList(),  // CIDR; empty = full tunnel / server-pushed
    val excludedRoutes: List<String> = emptyList(),  // e.g. LAN 192.168.0.0/16
    val allowLan: Boolean = false,
) {
    enum class AppMode { ALL, INCLUDE_ONLY, EXCLUDE }
}

/** Reference to a secret held by core/secrets (Keystore-wrapped). Never the secret itself. */
@Serializable
@JvmInline
value class SecretRef(val id: String)

/** Reference to a client certificate in the Android user credential store. */
@Serializable
data class CertRef(val keyChainAlias: String)

/** Stored as JSON in `profiles.settings_json`; the @SerialName values are a persistence contract. */
@Serializable
sealed interface ProtocolSettings {
    @Serializable
    @SerialName("wireguard")
    data class WireGuard(
        val privateKeyRef: SecretRef,
        val addresses: List<String>,
        val listenPort: Int? = null,
        val peers: List<Peer>,
    ) : ProtocolSettings {
        @Serializable
        data class Peer(
            val publicKey: String,
            val presharedKeyRef: SecretRef? = null,
            val endpoint: String,
            val allowedIps: List<String>,
            val persistentKeepalive: Int? = null,
        )
    }

    @Serializable
    @SerialName("openvpn")
    data class OpenVpn(
        val ovpnConfig: String,             // .ovpn text with inline certs, without its secret blocks
        val usernameRef: SecretRef? = null,
        val passwordRef: SecretRef? = null,
        val clientCert: CertRef? = null,    // instead of inline <cert>/<key>
        val keyMaterialRef: SecretRef? = null, // the secret inline blocks: <key>, <tls-crypt>, <pkcs12>, ...
        val keyPasswordRef: SecretRef? = null, // passphrase of an encrypted inline key
    ) : ProtocolSettings

    @Serializable
    @SerialName("ikev2")
    data class Ikev2(
        val server: String,
        val port: Int = 500,
        val remoteId: String? = null,
        val localId: String? = null,
        val serverCa: ServerCa = ServerCa.SystemStore,
        val auth: Auth,
        val ikeProposal: String? = null,    // strongSwan syntax, e.g. "aes256-sha256-modp2048"; null = defaults
        val espProposal: String? = null,
        val mobike: Boolean = true,
        /** Hybrid ML-KEM key exchange (RFC 9370) on top of the classic one; ignored when [ikeProposal] is set. */
        val postQuantum: PostQuantum = PostQuantum.OFF,
    ) : ProtocolSettings {
        @Serializable
        enum class PostQuantum {
            /** strongSwan's default proposals. */
            OFF,

            /** Offer ML-KEM-768/1024 after the classic exchange, and accept a server without it. */
            PREFER,

            /** Connect only if the server does ML-KEM too. */
            REQUIRE,
        }

        @Serializable
        sealed interface ServerCa {
            @Serializable @SerialName("system") data object SystemStore : ServerCa
            @Serializable @SerialName("pem") data class Pem(val pem: String) : ServerCa
            @Serializable @SerialName("keychain") data class KeyChainCa(val alias: String) : ServerCa
        }

        @Serializable
        sealed interface Auth {
            @Serializable @SerialName("psk")
            data class Psk(val pskRef: SecretRef) : Auth

            @Serializable @SerialName("eap-mschapv2")
            data class EapMschapv2(val username: String, val passwordRef: SecretRef) : Auth

            @Serializable @SerialName("eap-md5")
            data class EapMd5(val username: String, val passwordRef: SecretRef) : Auth

            @Serializable @SerialName("eap-tls")
            data class EapTls(val clientCert: CertRef) : Auth

            @Serializable @SerialName("certificate")
            data class Certificate(val clientCert: CertRef) : Auth        // IKEv2 pubkey (RSA/ECDSA)

            @Serializable @SerialName("certificate+eap")
            data class CertificateAndEap(val clientCert: CertRef, val username: String, val passwordRef: SecretRef) : Auth
        }
    }

    @Serializable
    @SerialName("sslvpn")
    data class SslVpn(
        val flavor: Flavor,
        val server: String,                 // URL or host[:port]
        val usernameRef: SecretRef? = null,
        val passwordRef: SecretRef? = null,
        val group: String? = null,          // AnyConnect auth group / GP gateway
        val clientCert: CertRef? = null,   // Android credential store: not usable by OpenConnect
        /** A client certificate with its key (PKCS#12, base64) and the file's password, in core/secrets. */
        val clientPkcs12Ref: SecretRef? = null,
        val clientPkcs12PasswordRef: SecretRef? = null,
        val serverCertPin: String? = null,  // "pin-sha256:..."
    ) : ProtocolSettings {
        enum class Flavor { ANYCONNECT, FORTINET, GLOBALPROTECT, PULSE, F5, ARRAY }
    }

    /** A NetBird mesh network (design 6.6): peers, routes and DNS come from the management server. */
    @Serializable
    @SerialName("netbird")
    data class Netbird(
        val managementUrl: String = DEFAULT_MANAGEMENT_URL,
        /** Registers this device without a browser sign-in. Kept: the device keeps its registration. */
        val setupKeyRef: SecretRef? = null,
        /** The name in the NetBird dashboard; null: the phone's name. */
        val deviceName: String? = null,
    ) : ProtocolSettings {
        companion object {
            const val DEFAULT_MANAGEMENT_URL = "https://api.netbird.io:443"
        }
    }

    /**
     * A Tailscale network (tailnet) through Tailscale's own client (design 6.6), or a Headscale
     * server: peers, routes and DNS come from the control server.
     */
    @Serializable
    @SerialName("tailscale")
    data class Tailscale(
        val controlUrl: String = DEFAULT_CONTROL_URL,
        /** Logs this device in without a browser (a pre-authorized key). Used on the first connection. */
        val authKeyRef: SecretRef? = null,
        /** The machine name in the admin console; null: the phone's name. */
        val deviceName: String? = null,
    ) : ProtocolSettings {
        companion object {
            const val DEFAULT_CONTROL_URL = "https://controlplane.tailscale.com"
        }
    }

    /**
     * A ZeroTier virtual network (design 6.6): addresses, routes and DNS come from the network's
     * controller (ZeroTier Central or a self-hosted one), which must authorize this device. The
     * device identity is kept in the app (EngineFiles), not here: it has no secrets.
     */
    @Serializable
    @SerialName("zerotier")
    data class Zerotier(
        /** 16 hex digits. */
        val networkId: String,
        /** Accept a default route (0.0.0.0/0, ::/0) from the network: all traffic through it. */
        val allowDefault: Boolean = false,
        /** Accept addresses and routes in public IP space, not only private ranges. */
        val allowGlobal: Boolean = false,
        /** Use the network's DNS servers and search domain. */
        val allowDns: Boolean = true,
        /** A custom planet (root servers) file, Base64; null: ZeroTier's own roots. */
        val planet: String? = null,
        /** Moons to orbit: their world id (10 or 16 hex digits), optionally ":seed". */
        val moons: List<String> = emptyList(),
    ) : ProtocolSettings
}

/** The same settings with every secret reference replaced by [map] (e.g. to copies of the secrets). */
fun ProtocolSettings.mapSecretRefs(map: (SecretRef) -> SecretRef): ProtocolSettings = when (this) {
    is ProtocolSettings.WireGuard -> copy(
        privateKeyRef = map(privateKeyRef),
        peers = peers.map { it.copy(presharedKeyRef = it.presharedKeyRef?.let(map)) },
    )
    is ProtocolSettings.OpenVpn -> copy(
        usernameRef = usernameRef?.let(map),
        passwordRef = passwordRef?.let(map),
        keyMaterialRef = keyMaterialRef?.let(map),
        keyPasswordRef = keyPasswordRef?.let(map),
    )
    is ProtocolSettings.SslVpn -> copy(
        usernameRef = usernameRef?.let(map),
        passwordRef = passwordRef?.let(map),
        clientPkcs12Ref = clientPkcs12Ref?.let(map),
        clientPkcs12PasswordRef = clientPkcs12PasswordRef?.let(map),
    )
    is ProtocolSettings.Netbird -> copy(setupKeyRef = setupKeyRef?.let(map))
    is ProtocolSettings.Tailscale -> copy(authKeyRef = authKeyRef?.let(map))
    is ProtocolSettings.Zerotier -> this
    is ProtocolSettings.Ikev2 -> copy(
        auth = when (val auth = auth) {
            is ProtocolSettings.Ikev2.Auth.Psk -> auth.copy(pskRef = map(auth.pskRef))
            is ProtocolSettings.Ikev2.Auth.EapMschapv2 -> auth.copy(passwordRef = map(auth.passwordRef))
            is ProtocolSettings.Ikev2.Auth.EapMd5 -> auth.copy(passwordRef = map(auth.passwordRef))
            is ProtocolSettings.Ikev2.Auth.CertificateAndEap -> auth.copy(passwordRef = map(auth.passwordRef))
            is ProtocolSettings.Ikev2.Auth.EapTls, is ProtocolSettings.Ikev2.Auth.Certificate -> auth
        },
    )
}

/** A mesh VPN (NetBird, Tailscale): the device joins a network and keeps an identity in the app. */
val ProtocolSettings.isMesh: Boolean get() = this is ProtocolSettings.Netbird || this is ProtocolSettings.Tailscale

/** A mesh VPN's join key (NetBird setup key, Tailscale auth key), or null. */
val ProtocolSettings.joinKeyRef: SecretRef?
    get() = when (this) {
        is ProtocolSettings.Netbird -> setupKeyRef
        is ProtocolSettings.Tailscale -> authKeyRef
        else -> null
    }

/** The same settings without a join key: the next registration signs in with the browser. */
fun ProtocolSettings.withoutJoinKey(): ProtocolSettings = when (this) {
    is ProtocolSettings.Netbird -> copy(setupKeyRef = null)
    is ProtocolSettings.Tailscale -> copy(authKeyRef = null)
    else -> this
}

/** "Office (copy)", or "Office (copy 2)" and so on when that name is taken (compared as [nameKey]). */
fun copyName(name: String, taken: Collection<String>): String {
    val keys = taken.mapTo(HashSet(), ::nameKey)
    return generateSequence(1) { it + 1 }
        .map { if (it == 1) "$name (copy)" else "$name (copy $it)" }
        .first { nameKey(it) !in keys }
}

/** Every secret the profile owns: its protocol's and its relay's. */
fun Profile.secretRefs(): List<SecretRef> = settings.secretRefs() + network.transport?.secretRefs().orEmpty()

/** The profile with every secret reference (protocol and relay) replaced by [map]. */
fun Profile.mapSecretRefs(map: (SecretRef) -> SecretRef): Profile = copy(
    settings = settings.mapSecretRefs(map),
    network = network.copy(transport = network.transport?.mapSecretRefs(map)),
)

/** Every secret a profile's protocol settings own in core/secrets (see [Profile.secretRefs] for all). */
fun ProtocolSettings.secretRefs(): List<SecretRef> = when (this) {
    is ProtocolSettings.WireGuard -> listOf(privateKeyRef) + peers.mapNotNull { it.presharedKeyRef }
    is ProtocolSettings.OpenVpn -> listOfNotNull(usernameRef, passwordRef, keyMaterialRef, keyPasswordRef)
    is ProtocolSettings.SslVpn -> listOfNotNull(usernameRef, passwordRef, clientPkcs12Ref, clientPkcs12PasswordRef)
    is ProtocolSettings.Netbird -> listOfNotNull(setupKeyRef)
    is ProtocolSettings.Tailscale -> listOfNotNull(authKeyRef)
    is ProtocolSettings.Zerotier -> emptyList()
    is ProtocolSettings.Ikev2 -> when (val auth = auth) {
        is ProtocolSettings.Ikev2.Auth.Psk -> listOf(auth.pskRef)
        is ProtocolSettings.Ikev2.Auth.EapMschapv2 -> listOf(auth.passwordRef)
        is ProtocolSettings.Ikev2.Auth.EapMd5 -> listOf(auth.passwordRef)
        is ProtocolSettings.Ikev2.Auth.CertificateAndEap -> listOf(auth.passwordRef)
        is ProtocolSettings.Ikev2.Auth.EapTls, is ProtocolSettings.Ikev2.Auth.Certificate -> emptyList()
    }
}
