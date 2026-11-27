/*
 * Export as a provisioning file: the reverse of ProvisioningParser, so a file exported here imports
 * on another device. Secrets are written in clear text (alg "none") unless the caller encrypts it.
 *
 * Locked profiles and groups and every rule not created by the user are left out: they belong to
 * whoever provisioned them, and a clone of them is refused for the same reason.
 */
package com.pathfinder.vpn.config.format

import com.pathfinder.vpn.core.model.ConnectTarget
import com.pathfinder.vpn.core.model.DnsFilterSettings
import com.pathfinder.vpn.core.model.FailoverGroup
import com.pathfinder.vpn.core.model.FirewallRule
import com.pathfinder.vpn.core.model.HealthCheck
import com.pathfinder.vpn.core.model.NetworkOptions
import com.pathfinder.vpn.core.model.Profile
import com.pathfinder.vpn.core.model.ProfileSource
import com.pathfinder.vpn.core.model.ProtocolSettings
import com.pathfinder.vpn.core.model.ProtocolSettings.Ikev2.Auth
import com.pathfinder.vpn.core.model.ProtocolSettings.Ikev2.ServerCa
import com.pathfinder.vpn.core.model.Transport
import com.pathfinder.vpn.core.model.splitCredentials
import com.pathfinder.vpn.core.model.SecretRef
import com.pathfinder.vpn.core.model.SplitTunnel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement

/** What the user owns on this device. The writer leaves out what belongs to an organization. */
data class ExportContent(
    val profiles: List<Profile>,
    val groups: List<FailoverGroup> = emptyList(),
    val firewallRules: List<FirewallRule> = emptyList(),
    val dnsFilter: DnsFilterSettings? = null,
    val defaultTarget: ConnectTarget? = null,
    val killSwitch: Boolean? = null,
    val firewallBlockByDefault: Boolean? = null,
)

data class ExportedFile(
    /** A version 1 provisioning file that [ProvisioningParser] reads back to the same profiles. */
    val text: String,
    val profiles: Int,
    val groups: Int,
    val rules: Int,
    /** What was left out or needs the user's attention on the other device. */
    val notes: List<String>,
)

/** Writes stored profiles as a provisioning file (the reverse of [ProvisioningParser]); see the file header for what is left out. */
object ProvisioningWriter {
    fun write(content: ExportContent, secret: (SecretRef) -> String?): ExportedFile {
        val notes = mutableListOf<String>()
        val locked = content.profiles.count { !it.exportable }
        if (locked > 0) notes += "$locked locked profile(s) were left out: they are managed by your organization"

        val profiles = content.profiles.filter { it.exportable }.mapNotNull { profile ->
            try {
                if (!ID.matches(profile.id)) fail("its id cannot be written to a file")
                profile.id to profile(profile, secret, notes)
            } catch (e: ProvisioningException) {
                null.also { notes += "Profile '${profile.name}' was left out: ${e.message}" }
            }
        }
        val ids = profiles.map { it.first }.toSet()

        val groups = content.groups.filter { !it.locked && it.source != ProfileSource.MANAGED_CONFIG }.mapNotNull { group ->
            val members = group.profileIds.filter(ids::contains)
            if (members.isEmpty() || !ID.matches(group.id)) {
                null.also { notes += "Failover group '${group.name}' was left out: none of its profiles were exported" }
            } else {
                group(group, members)
            }
        }
        val groupIds = groups.map { it.id }.toSet()

        val rules = content.firewallRules.filter { it.source == ProfileSource.USER && ID.matches(it.id) }.map(::rule)
        if (rules.isNotEmpty()) notes += "Firewall rules from a file are locked on the other device"

        val target = content.defaultTarget?.takeIf {
            when (it) {
                is ConnectTarget.Single -> it.profileId in ids
                is ConnectTarget.Group -> it.groupId in groupIds
            }
        }
        val settings = SettingsDto(killSwitch = content.killSwitch, defaultConnectTarget = target?.key)
            .takeIf { it.killSwitch != null || it.defaultConnectTarget != null }

        val payload = PayloadDto(
            mode = ModeDto.MERGE,
            profiles = profiles.map { json.encodeToJsonElement(it.second) },
            failoverGroups = groups.map { json.encodeToJsonElement(it) },
            firewallRules = rules.takeIf { it.isNotEmpty() }?.map { json.encodeToJsonElement(it) },
            firewallDefault = content.firewallBlockByDefault?.let { if (it) RuleActionDto.BLOCK else RuleActionDto.ALLOW },
            dnsFilter = content.dnsFilter?.let { json.encodeToJsonElement(dnsFilter(it)) },
            settings = settings,
        )
        val envelope = EnvelopeDto(
            format = ProvisioningParser.FORMAT,
            version = ProvisioningParser.VERSION,
            encryption = EncryptionDto("none"),
            payload = json.encodeToJsonElement(payload),
        )
        return ExportedFile(json.encodeToString(EnvelopeDto.serializer(), envelope) + "\n", profiles.size, groups.size, rules.size, notes)
    }

    private val Profile.exportable get() = !locked && source != ProfileSource.MANAGED_CONFIG

    private fun profile(profile: Profile, secret: (SecretRef) -> String?, notes: MutableList<String>): ProfileDto {
        fun value(ref: SecretRef) = secret(ref) ?: fail("one of its keys or passwords is missing")
        fun certNote(alias: String) {
            notes += "Profile '${profile.name}' uses the certificate '$alias' from Android's credential store: install it on the other device too"
        }
        val base = ProfileDto(
            id = profile.id,
            name = profile.name,
            protocol = ProtocolDto.entries.first { it.model == profile.protocol },
            locked = false,
            network = network(profile.network, ::value),
        )
        return when (val s = profile.settings) {
            is ProtocolSettings.WireGuard -> base.copy(
                wireguard = WireGuardDto(
                    privateKey = value(s.privateKeyRef),
                    addresses = s.addresses,
                    listenPort = s.listenPort,
                    peers = s.peers.map { PeerDto(it.publicKey, it.presharedKeyRef?.let(::value), it.endpoint, it.allowedIps, it.persistentKeepalive) },
                ),
            )
            is ProtocolSettings.OpenVpn -> {
                s.clientCert?.let { certNote(it.keyChainAlias) }
                // The secret inline blocks were split off at import; appended again they parse to the same profile.
                val config = listOfNotNull(s.ovpnConfig.trimEnd(), s.keyMaterialRef?.let(::value)?.trimEnd()).joinToString("\n") + "\n"
                val username = s.usernameRef?.let(::value)
                base.copy(
                    openvpn = OpenVpnDto(
                        config = config,
                        username = username,
                        password = username?.let { s.passwordRef?.let(::value).orEmpty() },
                        keyChainAlias = s.clientCert?.keyChainAlias,
                        keyPassword = s.keyPasswordRef?.let(::value),
                    ),
                )
            }
            is ProtocolSettings.Ikev2 -> {
                val ca = when (val ca = s.serverCa) {
                    ServerCa.SystemStore -> null
                    is ServerCa.Pem -> ServerCaDto(CaTypeDto.PEM, pem = ca.pem)
                    is ServerCa.KeyChainCa -> ServerCaDto(CaTypeDto.KEYCHAIN, keyChainAlias = ca.alias).also {
                        notes += "Profile '${profile.name}' trusts the CA certificate '${ca.alias}' installed on this device: install it on the other device too"
                    }
                }
                val auth = when (val a = s.auth) {
                    is Auth.Psk -> AuthDto(AuthTypeDto.PSK, psk = value(a.pskRef))
                    is Auth.EapMschapv2 -> AuthDto(AuthTypeDto.EAP_MSCHAPV2, username = a.username, password = value(a.passwordRef))
                    is Auth.EapMd5 -> AuthDto(AuthTypeDto.EAP_MD5, username = a.username, password = value(a.passwordRef))
                    is Auth.EapTls -> AuthDto(AuthTypeDto.EAP_TLS, keyChainAlias = a.clientCert.keyChainAlias)
                    is Auth.Certificate -> AuthDto(AuthTypeDto.CERTIFICATE, keyChainAlias = a.clientCert.keyChainAlias)
                    is Auth.CertificateAndEap -> AuthDto(
                        AuthTypeDto.CERTIFICATE_EAP,
                        username = a.username,
                        password = value(a.passwordRef),
                        keyChainAlias = a.clientCert.keyChainAlias,
                    )
                }
                auth.keyChainAlias?.let(::certNote)
                base.copy(
                    ikev2 = Ikev2Dto(
                        server = s.server,
                        port = s.port,
                        remoteId = s.remoteId,
                        localId = s.localId,
                        serverCa = ca,
                        auth = auth,
                        ikeProposal = s.ikeProposal,
                        espProposal = s.espProposal,
                        mobike = s.mobike,
                        postQuantum = PostQuantumDto.valueOf(s.postQuantum.name),
                    ),
                )
            }
            is ProtocolSettings.SslVpn -> {
                s.clientCert?.let { certNote(it.keyChainAlias) }
                val username = s.usernameRef?.let(::value)
                base.copy(
                    sslvpn = SslVpnDto(
                        flavor = FlavorDto.valueOf(s.flavor.name),
                        server = s.server,
                        group = s.group,
                        username = username,
                        password = username?.let { s.passwordRef?.let(::value).orEmpty() },
                        keyChainAlias = s.clientCert?.keyChainAlias,
                        pkcs12 = s.clientPkcs12Ref?.let(::value),
                        pkcs12Password = s.clientPkcs12Ref?.let { s.clientPkcs12PasswordRef?.let(::value) },
                        serverCertPin = s.serverCertPin,
                    ),
                )
            }
            is ProtocolSettings.Netbird -> {
                // The device's NetBird key stays here: the other device registers as a new peer.
                if (s.setupKeyRef == null) notes += "Profile '${profile.name}' has no setup key: the other device signs in to NetBird in the browser"
                base.copy(
                    netbird = NetbirdDto(
                        managementUrl = s.managementUrl.takeIf { it != ProtocolSettings.Netbird.DEFAULT_MANAGEMENT_URL },
                        setupKey = s.setupKeyRef?.let(::value),
                        deviceName = s.deviceName,
                    ),
                )
            }
            is ProtocolSettings.Tailscale -> {
                // This device's node key stays here: the other device joins as a new machine.
                if (s.authKeyRef == null) notes += "Profile '${profile.name}' has no auth key: the other device signs in to Tailscale in the browser"
                base.copy(
                    tailscale = TailscaleDto(
                        controlUrl = s.controlUrl.takeIf { it != ProtocolSettings.Tailscale.DEFAULT_CONTROL_URL },
                        authKey = s.authKeyRef?.let(::value),
                        deviceName = s.deviceName,
                    ),
                )
            }
            is ProtocolSettings.Zerotier -> {
                // This device's identity stays here: the other device is a new member to authorize.
                notes += "Profile '${profile.name}' joins ZeroTier as a new device: authorize it in the network's controller"
                base.copy(
                    zerotier = ZerotierDto(
                        networkId = s.networkId,
                        allowDefault = s.allowDefault,
                        allowGlobal = s.allowGlobal,
                        allowDns = s.allowDns,
                        planet = s.planet,
                        moons = s.moons,
                    ),
                )
            }
        }.also { if (!profile.enabled) notes +="Profile '${profile.name}' is disabled here but will be enabled on the other device" }
    }

    private fun network(n: NetworkOptions, value: (SecretRef) -> String): NetworkDto? {
        val split = n.splitTunnel.takeIf { it != SplitTunnel() }?.let {
            SplitTunnelDto(AppModeDto.valueOf(it.appMode.name), it.packages, it.includedRoutes, it.excludedRoutes, it.allowLan)
        }
        val transport = when (val t = n.transport) {
            null -> null
            is Transport.WebSocket -> {
                val credentials = t.credentialsRef?.let { splitCredentials(value(it)) }
                TransportDto(
                    "websocket", t.url, t.target, TransportModeDto.valueOf(t.mode.name), t.sni, t.headers, t.serverCertPin, t.pingSec,
                    username = credentials?.first, password = credentials?.second, clientCertAlias = t.clientCertAlias, maskFrames = t.maskFrames,
                )
            }
        }
        if (n.dnsServers.isEmpty() && n.searchDomains.isEmpty() && n.mtu == null && split == null && transport == null) return null
        return NetworkDto(n.dnsServers, n.searchDomains, n.mtu, split, transport)
    }

    private fun group(group: FailoverGroup, members: List<String>): FailoverGroupDto {
        val p = group.policy
        val check = when (val h = p.healthCheck) {
            HealthCheck.Handshake -> null
            is HealthCheck.HttpProbe -> HealthCheckDto(HealthTypeDto.HTTP, url = h.url, expectStatus = h.expectStatus)
            is HealthCheck.DnsProbe -> HealthCheckDto(HealthTypeDto.DNS, hostname = h.hostname)
            is HealthCheck.Ping -> HealthCheckDto(HealthTypeDto.PING, hostname = h.host)
        }
        return FailoverGroupDto(
            id = group.id,
            name = group.name,
            profiles = members,
            locked = false,
            policy = FailoverPolicyDto(
                connectTimeoutSec = p.connectTimeoutSec,
                healthCheck = check,
                retriesPerProfile = p.retriesPerProfile,
                onRuntimeFailure = RuntimeFailureDto.valueOf(p.onRuntimeFailure.name),
                failBack = p.failBack,
                failBackIntervalSec = p.failBackIntervalSec,
                loop = p.loop,
                checkIntervalSec = p.checkIntervalSec,
                failuresBeforeLost = p.failuresBeforeLost,
                order = MemberOrderDto.valueOf(p.order.name),
            ),
        )
    }

    private fun rule(r: FirewallRule) = FirewallRuleDto(
        id = r.id,
        enabled = r.enabled,
        action = RuleActionDto.valueOf(r.action.name),
        direction = DirectionDto.valueOf(r.direction.name),
        appPackage = r.appPackage,
        protocol = L4Dto.valueOf(r.protocol.name),
        destination = r.destination,
        ports = r.ports,
        priority = r.priority,
    )

    private fun dnsFilter(d: DnsFilterSettings) = DnsFilterDto(
        enabled = d.enabled,
        mode = when (d.mode) {
            DnsFilterSettings.Mode.UPSTREAM_FILTERING_DNS -> DnsModeDto.UPSTREAM
            DnsFilterSettings.Mode.LOCAL_BLOCKLIST -> DnsModeDto.LOCAL
        },
        upstream = d.upstream,
        blocklistUrls = d.blocklistUrls,
        allowlist = d.allowlist,
        denylist = d.denylist,
        blockDoh = d.blockDoh,
    )

    /** Defaults are left out so the file stays as short as one written by hand; nulls too. */
    private val json = Json {
        prettyPrint = true
        encodeDefaults = false
        explicitNulls = false
    }
}
