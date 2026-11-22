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
internal class EncryptionDto(
    val alg: String,
    val kid: String? = null,
    val enc: String? = null,
    // PBKDF2-SHA256-AES256GCM (ProvisioningCrypto)
    val iterations: Int? = null,
    val salt: String? = null,
    val nonce: String? = null,
)

@Serializable
internal class PayloadDto(
    val mode: ModeDto = ModeDto.MERGE,
    val profiles: List<JsonElement> = emptyList(),
    val failoverGroups: List<JsonElement> = emptyList(),
    /** Null: leave the rules alone. A list, even empty, replaces the rules from this source. */
    val firewallRules: List<JsonElement>? = null,
    /** What no rule matches: "allow" or "block". Null: leave the user's switch. */
    val firewallDefault: RuleActionDto? = null,
    /** Decoded on its own, so a mistake there does not reject the profiles. */
    val dnsFilter: JsonElement? = null,
    val settings: SettingsDto? = null,
)

@Serializable
internal class FirewallRuleDto(
    val id: String,
    val enabled: Boolean = true,
    val action: RuleActionDto,
    val direction: DirectionDto = DirectionDto.OUTBOUND,
    val appPackage: String? = null,
    val protocol: L4Dto = L4Dto.ANY,
    val destination: String? = null,
    val ports: String? = null,
    val priority: Int = 100,
)

@Serializable
internal enum class RuleActionDto { @SerialName("allow") ALLOW, @SerialName("block") BLOCK }

@Serializable
internal enum class DirectionDto { @SerialName("outbound") OUTBOUND, @SerialName("inbound") INBOUND }

@Serializable
internal enum class L4Dto { @SerialName("any") ANY, @SerialName("tcp") TCP, @SerialName("udp") UDP, @SerialName("icmp") ICMP }

@Serializable
internal class DnsFilterDto(
    val enabled: Boolean = true,
    val mode: DnsModeDto = DnsModeDto.UPSTREAM,
    val upstream: List<String> = emptyList(),
    val blocklistUrls: List<String> = emptyList(),
    val allowlist: List<String> = emptyList(),
    val denylist: List<String> = emptyList(),
    val blockDoh: Boolean = false,
)

@Serializable
internal enum class DnsModeDto { @SerialName("upstream_filtering_dns") UPSTREAM, @SerialName("local_blocklist") LOCAL }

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
    val checkIntervalSec: Int = 30,
    val failuresBeforeLost: Int = 2,
    val order: MemberOrderDto = MemberOrderDto.PRIORITY,
)

@Serializable
internal class HealthCheckDto(val type: HealthTypeDto, val url: String? = null, val expectStatus: Int = 204, val hostname: String? = null)

@Serializable
internal enum class HealthTypeDto { @SerialName("handshake") HANDSHAKE, @SerialName("http") HTTP, @SerialName("dns") DNS, @SerialName("ping") PING }

@Serializable
internal enum class RuntimeFailureDto { @SerialName("next") NEXT, @SerialName("retry_same") RETRY_SAME, @SerialName("stop") STOP }

@Serializable
internal enum class MemberOrderDto { @SerialName("priority") PRIORITY, @SerialName("fastest") FASTEST }

@Serializable
internal class SettingsDto(
    val killSwitch: Boolean? = null,
    val defaultConnectTarget: String? = null,
    val autoConnectOnBoot: Boolean? = null,
)

@Serializable
internal data class ProfileDto(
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
    val netbird: NetbirdDto? = null,
    val tailscale: TailscaleDto? = null,
    val zerotier: ZerotierDto? = null,
)

@Serializable
internal enum class ProtocolDto(val key: String, val model: Protocol) {
    @SerialName("wireguard") WIREGUARD("wireguard", Protocol.WIREGUARD),
    @SerialName("openvpn") OPENVPN("openvpn", Protocol.OPENVPN),
    @SerialName("ikev2") IKEV2("ikev2", Protocol.IKEV2),
    @SerialName("sslvpn") SSL_VPN("sslvpn", Protocol.SSL_VPN),
    @SerialName("netbird") NETBIRD("netbird", Protocol.NETBIRD),
    @SerialName("tailscale") TAILSCALE("tailscale", Protocol.TAILSCALE),
    @SerialName("zerotier") ZEROTIER("zerotier", Protocol.ZEROTIER),
}

@Serializable
internal class NetworkDto(
    val dns: List<String> = emptyList(),
    val searchDomains: List<String> = emptyList(),
    val mtu: Int? = null,
    val splitTunnel: SplitTunnelDto? = null,
    val transport: TransportDto? = null,
)

/** Reach the server through a relay; only "websocket" (a wstunnel server) so far. */
@Serializable
internal class TransportDto(
    val type: String,
    val url: String,
    val target: String? = null,
    val mode: TransportModeDto = TransportModeDto.AUTO,
    val sni: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val serverCertPin: String? = null,
    val pingSec: Int? = null,
    val username: String? = null,
    val password: String? = null,
    /** KeyChain alias tried first when the server asks for a client certificate. */
    val clientCertAlias: String? = null,
    /** False: frames carry an all-zero masking key (wstunnel without --websocket-mask-frame). */
    val maskFrames: Boolean = true,
)

@Serializable
internal enum class TransportModeDto { @SerialName("auto") AUTO, @SerialName("udp") UDP, @SerialName("tcp") TCP }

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
    val postQuantum: PostQuantumDto = PostQuantumDto.OFF,
)

@Serializable
internal enum class PostQuantumDto {
    @SerialName("off") OFF,
    @SerialName("prefer") PREFER,
    @SerialName("require") REQUIRE,
}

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
internal class NetbirdDto(
    /** Self-hosted servers; leave out for NetBird's cloud. */
    val managementUrl: String? = null,
    /** Registers the device without a browser sign-in. */
    val setupKey: String? = null,
    val deviceName: String? = null,
)

@Serializable
internal class TailscaleDto(
    /** Headscale or another control server; leave out for Tailscale. */
    val controlUrl: String? = null,
    /** A pre-authorized key: logs the device in without a browser. */
    val authKey: String? = null,
    val deviceName: String? = null,
)

@Serializable
internal class SslVpnDto(
    val flavor: FlavorDto,
    val server: String,
    val group: String? = null,
    val username: String? = null,
    val password: String? = null,
    val keyChainAlias: String? = null,
    /** Client certificate and key as a Base64 PKCS#12 file. */
    val pkcs12: String? = null,
    val pkcs12Password: String? = null,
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

@Serializable
internal class ZerotierDto(
    /** 16 hex digits. */
    val networkId: String? = null,
    /** Accept a default route from the network (all traffic through it). */
    val allowDefault: Boolean = false,
    /** Accept addresses and routes in public IP space. */
    val allowGlobal: Boolean = false,
    /** Use the network's DNS. */
    val allowDns: Boolean = true,
    /** A custom planet file (root servers), Base64. */
    val planet: String? = null,
    /** Moons to orbit: "worldId" or "worldId:seed". */
    val moons: List<String> = emptyList(),
)
