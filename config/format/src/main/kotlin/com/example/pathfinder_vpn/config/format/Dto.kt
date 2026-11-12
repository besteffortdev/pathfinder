package com.example.pathfinder_vpn.config.format

import com.example.pathfinder_vpn.core.model.Protocol
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

// Wire format of version 1 files. Keep in sync with schema/vpn-provisioning.schema.json.

@Serializable
internal class EnvelopeDto(
    val format: String,
    val version: Int,
    val encryption: EncryptionDto,
    val payload: JsonElement,
    val signature: JsonElement? = null,
)

@Serializable
internal class EncryptionDto(val alg: String, val kid: String? = null, val enc: String? = null)

@Serializable
internal class PayloadDto(
    val mode: ModeDto = ModeDto.MERGE,
    val profiles: List<JsonElement> = emptyList(),
    val failoverGroups: List<JsonElement> = emptyList(),
    val firewallRules: JsonElement? = null,
    val dnsFilter: JsonElement? = null,
    val settings: SettingsDto? = null,
)

@Serializable
internal enum class ModeDto { @SerialName("merge") MERGE, @SerialName("replace") REPLACE }

@Serializable
internal class FailoverGroupDto(
    val id: String,
    val name: String,
    val profiles: List<String>,
    val locked: Boolean = true,
    val policy: FailoverPolicyDto = FailoverPolicyDto(),
)

@Serializable
internal class FailoverPolicyDto(
    val connectTimeoutSec: Int = 15,
    val healthCheck: HealthCheckDto? = null,
    val retriesPerProfile: Int = 1,
    val onRuntimeFailure: RuntimeFailureDto = RuntimeFailureDto.NEXT,
    val failBack: Boolean = false,
    val failBackIntervalSec: Int = 300,
    val loop: Boolean = true,
)

@Serializable
internal class HealthCheckDto(val type: HealthTypeDto, val url: String? = null, val expectStatus: Int = 204, val hostname: String? = null)

@Serializable
internal enum class HealthTypeDto { @SerialName("handshake") HANDSHAKE, @SerialName("http") HTTP, @SerialName("dns") DNS }

@Serializable
internal enum class RuntimeFailureDto { @SerialName("next") NEXT, @SerialName("retry_same") RETRY_SAME, @SerialName("stop") STOP }

@Serializable
internal class SettingsDto(
    val killSwitch: Boolean? = null,
    val defaultConnectTarget: String? = null,
    val autoConnectOnBoot: Boolean? = null,
)

@Serializable
internal class ProfileDto(
    val id: String,
    val name: String,
    val protocol: ProtocolDto,
    val locked: Boolean = true,
    val network: NetworkDto? = null,
    val wireguardConf: String? = null,
    val wireguard: WireGuardDto? = null,
    val openvpn: OpenVpnDto? = null,
    val ikev2: Ikev2Dto? = null,
    val sslvpn: SslVpnDto? = null,
)

@Serializable
internal enum class ProtocolDto(val key: String, val model: Protocol) {
    @SerialName("wireguard") WIREGUARD("wireguard", Protocol.WIREGUARD),
    @SerialName("openvpn") OPENVPN("openvpn", Protocol.OPENVPN),
    @SerialName("ikev2") IKEV2("ikev2", Protocol.IKEV2),
    @SerialName("sslvpn") SSL_VPN("sslvpn", Protocol.SSL_VPN),
}

@Serializable
internal class NetworkDto(
    val dns: List<String> = emptyList(),
    val searchDomains: List<String> = emptyList(),
    val mtu: Int? = null,
    val splitTunnel: SplitTunnelDto? = null,
)

@Serializable
internal class SplitTunnelDto(
    val appMode: AppModeDto = AppModeDto.ALL,
    val packages: List<String> = emptyList(),
    val includedRoutes: List<String> = emptyList(),
    val excludedRoutes: List<String> = emptyList(),
    val allowLan: Boolean = false,
)

@Serializable
internal enum class AppModeDto { @SerialName("all") ALL, @SerialName("include_only") INCLUDE_ONLY, @SerialName("exclude") EXCLUDE }

@Serializable
internal class WireGuardDto(
    val privateKey: String,
    val addresses: List<String>,
    val listenPort: Int? = null,
    val peers: List<PeerDto>,
)

@Serializable
internal class PeerDto(
    val publicKey: String,
    val presharedKey: String? = null,
    val endpoint: String,
    val allowedIps: List<String>,
    val persistentKeepalive: Int? = null,
)

@Serializable
internal class OpenVpnDto(
    val config: String,
    val username: String? = null,
    val password: String? = null,
    val keyChainAlias: String? = null,
    val keyPassword: String? = null,
)

@Serializable
internal class Ikev2Dto(
    val server: String,
    val port: Int = 500,
    val remoteId: String? = null,
    val localId: String? = null,
    val serverCa: ServerCaDto? = null,
    val auth: AuthDto,
    val ikeProposal: String? = null,
    val espProposal: String? = null,
    val mobike: Boolean = true,
)

@Serializable
internal class ServerCaDto(val type: CaTypeDto, val pem: String? = null, val keyChainAlias: String? = null)

@Serializable
internal enum class CaTypeDto { @SerialName("system") SYSTEM, @SerialName("pem") PEM, @SerialName("keychain") KEYCHAIN }

@Serializable
internal class AuthDto(
    val type: AuthTypeDto,
    val psk: String? = null,
    val username: String? = null,
    val password: String? = null,
    val keyChainAlias: String? = null,
)

@Serializable
internal enum class AuthTypeDto(val key: String) {
    @SerialName("psk") PSK("psk"),
    @SerialName("eap-mschapv2") EAP_MSCHAPV2("eap-mschapv2"),
    @SerialName("eap-md5") EAP_MD5("eap-md5"),
    @SerialName("eap-tls") EAP_TLS("eap-tls"),
    @SerialName("certificate") CERTIFICATE("certificate"),
    @SerialName("certificate+eap") CERTIFICATE_EAP("certificate+eap"),
}

@Serializable
internal class SslVpnDto(
    val flavor: FlavorDto,
    val server: String,
    val group: String? = null,
    val username: String? = null,
    val password: String? = null,
    val keyChainAlias: String? = null,
    val serverCertPin: String? = null,
)

/** Names match ProtocolSettings.SslVpn.Flavor. */
@Serializable
internal enum class FlavorDto {
    @SerialName("anyconnect") ANYCONNECT,
    @SerialName("fortinet") FORTINET,
    @SerialName("globalprotect") GLOBALPROTECT,
    @SerialName("pulse") PULSE,
    @SerialName("f5") F5,
    @SerialName("array") ARRAY,
}
