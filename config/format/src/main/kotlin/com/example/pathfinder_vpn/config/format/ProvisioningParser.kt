package com.example.pathfinder_vpn.config.format

import com.example.pathfinder_vpn.config.parsers.IpLiterals
import com.example.pathfinder_vpn.config.parsers.OvpnParser
import com.example.pathfinder_vpn.config.parsers.WireGuardConf
import com.example.pathfinder_vpn.config.parsers.WireGuardConfParser
import com.example.pathfinder_vpn.core.model.CertRef
import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.DnsFilterSettings
import com.example.pathfinder_vpn.core.model.FirewallRule
import com.example.pathfinder_vpn.core.model.ServerCertPin
import com.example.pathfinder_vpn.core.model.FailoverGroup
import com.example.pathfinder_vpn.core.model.FailoverPolicy
import com.example.pathfinder_vpn.core.model.HealthCheck
import com.example.pathfinder_vpn.core.model.NetworkOptions
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.ProfileSource
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.ProtocolSettings.Ikev2.Auth
import com.example.pathfinder_vpn.core.model.ProtocolSettings.Ikev2.ServerCa
import com.example.pathfinder_vpn.core.model.MemberOrder
import com.example.pathfinder_vpn.core.model.RuntimeFailureAction
import com.example.pathfinder_vpn.core.model.SecretRef
import com.example.pathfinder_vpn.core.model.SplitTunnel
import com.example.pathfinder_vpn.core.model.Transport
import com.example.pathfinder_vpn.core.model.label
import com.example.pathfinder_vpn.core.model.supportsTransport
import com.example.pathfinder_vpn.core.model.transportProblem
import com.example.pathfinder_vpn.core.model.nameKey
import com.example.pathfinder_vpn.core.model.resolveTarget
import com.example.pathfinder_vpn.core.model.ZerotierIds
import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.time.Instant
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

enum class ImportMode { MERGE, REPLACE }

/** A validated profile. Its secrets are still in clear text, under the refs the profile points to. */
data class ProfileDraft(val profile: Profile, val secrets: Map<SecretRef, String>)

data class ParsedProvisioning(
    val mode: ImportMode,
    val profiles: List<ProfileDraft>,
    /** Every profile id in the file, valid or not: replace mode never removes these. */
    val mentionedIds: Set<String>,
    val groups: List<FailoverGroup> = emptyList(),
    /** Every group id in the file, valid or not. */
    val mentionedGroupIds: Set<String> = emptySet(),
    /** settings.defaultConnectTarget as written: an id or a name, optionally after "profile:" or "group:" ([resolveTarget]). */
    val defaultTargetRef: String? = null,
    /** Names of later profiles and groups left out because an earlier one in the file has the same name. */
    val duplicateNames: List<String> = emptyList(),
    /** settings.killSwitch: sets the user's switch, which the managed policy may still override. */
    val killSwitch: Boolean? = null,
    /** Null: the file has no firewallRules, leave the stored ones. Otherwise this source's rules (bad ones left out). */
    val firewallRules: List<FirewallRule>? = null,
    /** firewallDefault: sets the user's "block by default" switch, which the managed policy may still override. */
    val firewallBlockByDefault: Boolean? = null,
    /** Replaces the user's DNS filter settings. */
    val dnsFilter: DnsFilterSettings? = null,
    /** Per item: one bad profile does not block the others. */
    val errors: List<String>,
    val warnings: List<String>,
) {
    /** [defaultTargetRef] among this file's own profiles and groups; the import also looks at the stored ones. */
    val defaultTarget: ConnectTarget?
        get() = defaultTargetRef?.let { ref -> resolveTarget(ref, profiles.map { it.profile }, groups) }
}

/** The whole file is unusable. The message is shown to the admin as is. */
class ProvisioningException(message: String) : Exception(message)

/** Reads version 1 provisioning files (design section 5). */
object ProvisioningParser {
    const val FORMAT = "vpn-provisioning"
    const val VERSION = 1

    fun isProvisioningFile(name: String) =
        name.endsWith(".vpnconf.json", ignoreCase = true) || name.endsWith(".vpnconf", ignoreCase = true)

    fun parse(
        text: String,
        source: ProfileSource,
        now: Instant,
        newRef: () -> SecretRef = { SecretRef(UUID.randomUUID().toString()) },
    ): Result<ParsedProvisioning> = try {
        Result.success(Reader(source, now, newRef).read(text))
    } catch (e: ProvisioningException) {
        Result.failure(e)
    }
}

private val json = Json { ignoreUnknownKeys = false }

private interface PayloadDecryptor {
    val alg: String
    fun decrypt(envelope: EnvelopeDto): JsonObject
}

/** Encrypted payloads are opened before parsing, so only clear text reaches the parser. */
private object NoneDecryptor : PayloadDecryptor {
    override val alg = "none"
    override fun decrypt(envelope: EnvelopeDto) =
        envelope.payload as? JsonObject ?: fail("'payload' must be a JSON object when encryption.alg is \"none\"")
}

private val DECRYPTORS = listOf<PayloadDecryptor>(NoneDecryptor).associateBy { it.alg }

internal val ID = Regex("[A-Za-z0-9._-]{1,64}")
private val DOMAIN = Regex("[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?(\\.[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?)*")
private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

private class Reader(val source: ProfileSource, val now: Instant, val newRef: () -> SecretRef) {
    val errors = mutableListOf<String>()
    val warnings = linkedSetOf<String>()

    fun read(text: String): ParsedProvisioning {
        val root = try {
            json.parseToJsonElement(text.removePrefix("﻿"))
        } catch (e: IllegalArgumentException) {
            fail("Not valid JSON: ${e.message.orEmpty().lineSequence().first()}")
        }
        val envelope = decode(EnvelopeDto.serializer(), root, "Envelope")
        if (envelope.format != ProvisioningParser.FORMAT) fail("Not a provisioning file: 'format' must be \"${ProvisioningParser.FORMAT}\"")
        if (envelope.version != ProvisioningParser.VERSION) {
            fail("Version ${envelope.version} files need a newer app; this one reads version ${ProvisioningParser.VERSION}")
        }
        // Decrypted before parsing (ProvisioningCrypto, ProvisioningKeys), where the user can be asked or the key is.
        if (envelope.encryption.alg == ProvisioningCrypto.ALG) fail("The file is encrypted with a password, which is needed to read it")
        if (envelope.encryption.alg == ProvisioningKeys.ALG) fail("The file is encrypted for an organization key, which is needed to read it")
        val decryptor = DECRYPTORS[envelope.encryption.alg]
            ?: fail("Encryption '${envelope.encryption.alg}' is not supported by this version of the app")
        if (envelope.signature != null) warnings += "The file is signed, but this version does not check signatures yet"
        val payload = decode(PayloadDto.serializer(), decryptor.decrypt(envelope), "payload")

        val drafts = mutableListOf<ProfileDraft>()
        val seen = mutableSetOf<String>()
        val mentioned = mutableSetOf<String>()
        // Profiles and groups share names (a default connection may name either): the first one wins.
        val names = mutableSetOf<String>()
        val duplicateNames = mutableListOf<String>()
        fun claimName(name: String) {
            if (!names.add(nameKey(name))) {
                duplicateNames += name.trim()
                fail("an earlier profile or group in this file is also called '${name.trim()}', so this one was ignored")
            }
        }
        payload.profiles.forEachIndexed { index, element ->
            val id = ((element as? JsonObject)?.get("id") as? JsonPrimitive)?.takeIf { it.isString }?.content
            id?.let(mentioned::add)
            try {
                val dto = decode(ProfileDto.serializer(), element, null)
                if (!seen.add(dto.id)) fail("an earlier profile in this file has the same id")
                val draft = profile(dto)
                claimName(draft.profile.name)
                drafts += draft
            } catch (e: ProvisioningException) {
                errors += "${if (id != null) "Profile '$id'" else "profiles[$index]"}: ${e.message}"
            }
        }

        val groups = mutableListOf<FailoverGroup>()
        val seenGroups = mutableSetOf<String>()
        val mentionedGroups = mutableSetOf<String>()
        payload.failoverGroups.forEachIndexed { index, element ->
            val id = ((element as? JsonObject)?.get("id") as? JsonPrimitive)?.takeIf { it.isString }?.content
            id?.let(mentionedGroups::add)
            try {
                val dto = decode(FailoverGroupDto.serializer(), element, null)
                if (!seenGroups.add(dto.id)) fail("an earlier group in this file has the same id")
                val group = group(dto)
                claimName(group.name)
                groups += group
            } catch (e: ProvisioningException) {
                errors += "${if (id != null) "Failover group '$id'" else "failoverGroups[$index]"}: ${e.message}"
            }
        }

        val rules = payload.firewallRules?.let { FilterParsing.rules(it, source) }
        rules?.errors?.let(errors::addAll)
        val dnsFilter = payload.dnsFilter?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.let {
            try {
                FilterParsing.dnsFilter(it)
            } catch (e: ProvisioningException) {
                null.also { errors += e.message.orEmpty() }
            }
        }
        payload.settings?.autoConnectOnBoot?.let { warnings += "settings.autoConnectOnBoot is not supported yet and was ignored" }

        return ParsedProvisioning(
            mode = if (payload.mode == ModeDto.REPLACE) ImportMode.REPLACE else ImportMode.MERGE,
            profiles = drafts,
            mentionedIds = mentioned,
            groups = groups,
            mentionedGroupIds = mentionedGroups,
            defaultTargetRef = payload.settings?.defaultConnectTarget?.let {
                it.trim().ifEmpty { null.also { errors += "settings.defaultConnectTarget must name a profile or a group" } }
            },
            duplicateNames = duplicateNames,
            killSwitch = payload.settings?.killSwitch,
            firewallRules = rules?.rules,
            firewallBlockByDefault = payload.firewallDefault?.let { it == RuleActionDto.BLOCK },
            dnsFilter = dnsFilter,
            errors = errors,
            warnings = warnings.toList(),
        )
    }

    private fun group(dto: FailoverGroupDto): FailoverGroup {
        if (!ID.matches(dto.id)) fail("'id' may only use letters, digits, '.', '_' and '-' (at most 64)")
        if (dto.name.isBlank() || dto.name.length > 100) fail("'name' must be 1 to 100 characters")
        if (dto.profiles.isEmpty()) fail("'profiles' must name at least one profile")
        dto.profiles.firstOrNull { !ID.matches(it) }?.let { fail("'profiles': '$it' is not a profile id") }
        if (dto.profiles.toSet().size != dto.profiles.size) fail("'profiles' names a profile twice")
        val p = dto.policy
        if (p.connectTimeoutSec !in 1..300) fail("policy.connectTimeoutSec must be from 1 to 300")
        if (p.retriesPerProfile !in 1..10) fail("policy.retriesPerProfile must be from 1 to 10")
        if (p.failBackIntervalSec !in 30..86_400) fail("policy.failBackIntervalSec must be from 30 to 86400")
        if (p.checkIntervalSec !in 5..3_600) fail("policy.checkIntervalSec must be from 5 to 3600")
        if (p.failuresBeforeLost !in 1..10) fail("policy.failuresBeforeLost must be from 1 to 10")
        val check = p.healthCheck?.let { h ->
            when (h.type) {
                HealthTypeDto.HANDSHAKE -> HealthCheck.Handshake
                HealthTypeDto.HTTP -> {
                    val url = required(h.url, "policy.healthCheck.url")
                    if (!url.startsWith("https://") && !url.startsWith("http://")) fail("policy.healthCheck.url must be an http:// or https:// URL")
                    if (h.expectStatus !in 100..599) fail("policy.healthCheck.expectStatus must be an HTTP status")
                    HealthCheck.HttpProbe(url, h.expectStatus)
                }
                HealthTypeDto.DNS -> HealthCheck.DnsProbe(
                    required(h.hostname, "policy.healthCheck.hostname").also { if (!DOMAIN.matches(it)) fail("policy.healthCheck.hostname is not a domain name") },
                )
                HealthTypeDto.PING -> HealthCheck.Ping(
                    required(h.hostname, "policy.healthCheck.hostname").also {
                        if (!DOMAIN.matches(it) && !IpLiterals.isIp(it)) fail("policy.healthCheck.hostname is not an address or a domain name")
                    },
                )
            }
        } ?: HealthCheck.Handshake
        val policy = FailoverPolicy(
            connectTimeoutSec = p.connectTimeoutSec,
            healthCheck = check,
            retriesPerProfile = p.retriesPerProfile,
            onRuntimeFailure = RuntimeFailureAction.valueOf(p.onRuntimeFailure.name),
            failBack = p.failBack,
            failBackIntervalSec = p.failBackIntervalSec,
            loop = p.loop,
            checkIntervalSec = p.checkIntervalSec,
            failuresBeforeLost = p.failuresBeforeLost,
            order = MemberOrder.valueOf(p.order.name),
        )
        return FailoverGroup(dto.id, dto.name.trim(), dto.profiles, policy, source, dto.locked)
    }

    private fun profile(dto: ProfileDto): ProfileDraft {
        if (!ID.matches(dto.id)) fail("'id' may only use letters, digits, '.', '_' and '-' (at most 64)")
        if (dto.name.isBlank() || dto.name.length > 100) fail("'name' must be 1 to 100 characters")
        val blocks = listOfNotNull(
            "wireguard".takeIf { dto.wireguard != null || dto.wireguardConf != null },
            "openvpn".takeIf { dto.openvpn != null },
            "ikev2".takeIf { dto.ikev2 != null },
            "sslvpn".takeIf { dto.sslvpn != null },
            "netbird".takeIf { dto.netbird != null },
            "tailscale".takeIf { dto.tailscale != null },
            "zerotier".takeIf { dto.zerotier != null },
        )
        blocks.firstOrNull { it != dto.protocol.key }?.let { fail("has '$it' settings but 'protocol' is \"${dto.protocol.key}\"") }

        val secrets = LinkedHashMap<SecretRef, String>()
        val secret = { value: String -> newRef().also { secrets[it] = value } }
        var network = network(dto.network, secret)
        val settings = when (dto.protocol) {
            ProtocolDto.WIREGUARD -> {
                val conf = wireGuardConf(dto)
                // The profile's own network block wins over the .conf's DNS and MTU.
                network = network.copy(
                    dnsServers = network.dnsServers.ifEmpty { conf.dnsServers },
                    searchDomains = network.searchDomains.ifEmpty { conf.searchDomains },
                    mtu = network.mtu ?: conf.mtu,
                )
                ProtocolSettings.WireGuard(
                    privateKeyRef = secret(conf.privateKey),
                    addresses = conf.addresses,
                    listenPort = conf.listenPort,
                    peers = conf.peers.map {
                        ProtocolSettings.WireGuard.Peer(it.publicKey, it.presharedKey?.let(secret), it.endpoint, it.allowedIps, it.persistentKeepalive)
                    },
                )
            }
            ProtocolDto.OPENVPN -> openVpn(dto.id, dto.openvpn ?: fail("an openvpn profile needs an 'openvpn' block"), secret)
            ProtocolDto.IKEV2 -> ikev2(dto.ikev2 ?: fail("an ikev2 profile needs an 'ikev2' block"), secret)
            ProtocolDto.SSL_VPN -> sslVpn(dto.sslvpn ?: fail("an sslvpn profile needs an 'sslvpn' block"), secret)
            // Nothing set: NetBird's cloud, with a browser sign-in.
            ProtocolDto.NETBIRD -> netbird(dto.netbird ?: NetbirdDto(), secret)
            // Nothing set: Tailscale, with a browser sign-in.
            ProtocolDto.TAILSCALE -> tailscale(dto.tailscale ?: TailscaleDto(), secret)
            ProtocolDto.ZEROTIER -> zerotier(dto.zerotier ?: fail("a zerotier profile needs a 'zerotier' block with its networkId"))
        }
        network.transport?.let { transport ->
            if (!dto.protocol.model.supportsTransport()) fail("network.transport: ${dto.protocol.model.label()} can't go over a WebSocket")
            transportProblem(transport, settings)?.let { fail("network.transport: $it") }
        }
        val profile = Profile(dto.id, dto.name.trim(), dto.protocol.model, source, dto.locked, network, settings, now)
        return ProfileDraft(profile, secrets)
    }

    private fun wireGuardConf(dto: ProfileDto): WireGuardConf {
        val text = when {
            dto.wireguardConf != null && dto.wireguard != null -> fail("use 'wireguardConf' or 'wireguard', not both")
            dto.wireguardConf != null -> dto.wireguardConf
            dto.wireguard != null -> dto.wireguard.toConfText()
            else -> fail("a wireguard profile needs 'wireguardConf' or 'wireguard'")
        }
        return WireGuardConfParser.parse(text).getOrElse { fail("WireGuard settings: ${it.message}") }
    }

    /** Structured fields go through the .conf parser too, so there is one set of rules. */
    private fun WireGuardDto.toConfText() = buildString {
        fun line(key: String, value: Any?) {
            val text = value?.toString() ?: return
            if (text.any { it == '\n' || it == '\r' || it == '#' }) fail("wireguard: '$key' must be a single line")
            appendLine("$key = $text")
        }
        appendLine("[Interface]")
        line("PrivateKey", privateKey)
        line("Address", addresses.joinToString())
        line("ListenPort", listenPort)
        for (peer in peers) {
            appendLine("[Peer]")
            line("PublicKey", peer.publicKey)
            line("PresharedKey", peer.presharedKey)
            line("Endpoint", peer.endpoint)
            line("AllowedIPs", peer.allowedIps.joinToString())
            line("PersistentKeepalive", peer.persistentKeepalive)
        }
    }

    private fun network(dto: NetworkDto?, secret: (String) -> SecretRef): NetworkOptions {
        dto ?: return NetworkOptions()
        dto.dns.forEach { if (!IpLiterals.isIp(it)) fail("network.dns: '$it' is not an IP address") }
        dto.searchDomains.forEach { if (!DOMAIN.matches(it)) fail("network.searchDomains: '$it' is not a domain name") }
        dto.mtu?.let { if (it !in 576..65535) fail("network.mtu must be from 576 to 65535") }
        val split = dto.splitTunnel?.let { st ->
            st.packages.forEach { if (!PACKAGE.matches(it)) fail("network.splitTunnel.packages: '$it' is not a package name") }
            (st.includedRoutes + st.excludedRoutes).forEach { if (!IpLiterals.isCidr(it)) fail("network.splitTunnel: '$it' is not a CIDR route") }
            SplitTunnel(SplitTunnel.AppMode.valueOf(st.appMode.name), st.packages, st.includedRoutes, st.excludedRoutes, st.allowLan)
        } ?: SplitTunnel()
        val transport = dto.transport?.let { t ->
            if (t.type != "websocket") fail("network.transport.type must be \"websocket\"")
            if (t.username != null && ':' in t.username) fail("network.transport.username can't contain ':'")
            if ((t.username == null) != (t.password == null)) fail("network.transport needs both 'username' and 'password', or neither")
            Transport.WebSocket(
                credentialsRef = t.username?.let { secret("$it:${t.password}") },
                url = t.url.trim(),
                target = t.target?.trim()?.takeIf { it.isNotEmpty() },
                mode = Transport.WebSocket.Mode.valueOf(t.mode.name),
                sni = t.sni?.trim()?.takeIf { it.isNotEmpty() },
                headers = t.headers,
                serverCertPin = t.serverCertPin?.trim()?.takeIf { it.isNotEmpty() },
                pingSec = t.pingSec,
                clientCertAlias = t.clientCertAlias?.trim()?.takeIf { it.isNotEmpty() },
                maskFrames = t.maskFrames,
            )
        }
        return NetworkOptions(dto.dns, dto.searchDomains, dto.mtu, split, transport)
    }

    /** The .ovpn goes through the wizard's parser; its secret blocks and inline credentials go to the secret store. */
    private fun openVpn(id: String, dto: OpenVpnDto, secret: (String) -> SecretRef): ProtocolSettings.OpenVpn {
        if (dto.config.isBlank()) fail("openvpn.config is empty")
        credentials(dto.username, dto.password, "openvpn")
        val ovpn = OvpnParser.parse(dto.config).getOrElse { fail("openvpn.config: ${it.message}") }
        val username = dto.username ?: ovpn.username
        val password = dto.password ?: ovpn.password
        // Per-user credentials are often unknown to the admin: the user enters them in the app.
        if (!ovpn.needsCredentials && dto.username != null) fail("openvpn: 'username' and 'password' need an 'auth-user-pass' line in the configuration")
        if (ovpn.keyEncrypted && dto.keyPassword == null) fail("openvpn: the private key is encrypted, add 'keyPassword'")
        val alias = dto.keyChainAlias?.let { required(it, "openvpn.keyChainAlias") }
        if (alias != null && ovpn.hasClientCert) fail("openvpn: use 'keyChainAlias' or an inline certificate and key, not both")
        if (alias == null && ovpn.needsCertificate) fail("openvpn: the configuration has no client certificate, add 'keyChainAlias' or credentials")
        ovpn.warnings.forEach { warnings += "Profile '$id': $it" }
        if (ovpn.needsCredentials && username == null) warnings += "Profile '$id': the user will be asked for a username and password"
        return ProtocolSettings.OpenVpn(
            ovpnConfig = ovpn.config,
            usernameRef = username?.let(secret),
            passwordRef = password?.let(secret),
            clientCert = alias?.let(::CertRef),
            keyMaterialRef = ovpn.keyMaterial?.let(secret),
            keyPasswordRef = dto.keyPassword?.let(secret),
        )
    }

    private fun ikev2(dto: Ikev2Dto, secret: (String) -> SecretRef): ProtocolSettings.Ikev2 {
        host(dto.server, "ikev2.server")
        if (dto.port !in 1..65535) fail("ikev2.port must be from 1 to 65535")
        val caDto = dto.serverCa
        val ca = if (caDto == null) ServerCa.SystemStore else when (caDto.type) {
            CaTypeDto.SYSTEM -> ServerCa.SystemStore
            CaTypeDto.PEM -> ServerCa.Pem(
                caDto.pem?.takeIf { "-----BEGIN CERTIFICATE-----" in it } ?: fail("ikev2.serverCa.pem must hold a PEM certificate"),
            )
            CaTypeDto.KEYCHAIN -> ServerCa.KeyChainCa(required(caDto.keyChainAlias, "ikev2.serverCa.keyChainAlias"))
        }
        val a = dto.auth
        fun need(value: String?, field: String) = required(value, "ikev2.auth.$field (for \"${a.type.key}\")")
        val auth = when (a.type) {
            AuthTypeDto.PSK -> Auth.Psk(secret(need(a.psk, "psk")))
            AuthTypeDto.EAP_MSCHAPV2 -> Auth.EapMschapv2(need(a.username, "username"), secret(need(a.password, "password")))
            AuthTypeDto.EAP_MD5 -> Auth.EapMd5(need(a.username, "username"), secret(need(a.password, "password")))
            AuthTypeDto.EAP_TLS -> Auth.EapTls(CertRef(need(a.keyChainAlias, "keyChainAlias")))
            AuthTypeDto.CERTIFICATE -> Auth.Certificate(CertRef(need(a.keyChainAlias, "keyChainAlias")))
            AuthTypeDto.CERTIFICATE_EAP -> Auth.CertificateAndEap(
                CertRef(need(a.keyChainAlias, "keyChainAlias")),
                need(a.username, "username"),
                secret(need(a.password, "password")),
            )
        }
        return ProtocolSettings.Ikev2(
            server = dto.server.trim(),
            port = dto.port,
            remoteId = dto.remoteId,
            localId = dto.localId,
            serverCa = ca,
            auth = auth,
            ikeProposal = dto.ikeProposal,
            espProposal = dto.espProposal,
            mobike = dto.mobike,
            postQuantum = ProtocolSettings.Ikev2.PostQuantum.valueOf(dto.postQuantum.name),
        )
    }

    private fun netbird(dto: NetbirdDto, secret: (String) -> SecretRef): ProtocolSettings.Netbird {
        val url = dto.managementUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { serverUrl(it, "netbird.managementUrl", "https://netbird.example.com:443") }
        val key = dto.setupKey?.trim()?.takeIf { it.isNotEmpty() }
        if (key != null && key.any(Char::isWhitespace)) fail("netbird.setupKey must not contain spaces")
        val name = dto.deviceName?.trim()?.takeIf { it.isNotEmpty() }
        if (name != null && name.length > 64) fail("netbird.deviceName must be at most 64 characters")
        return ProtocolSettings.Netbird(
            managementUrl = url ?: ProtocolSettings.Netbird.DEFAULT_MANAGEMENT_URL,
            setupKeyRef = key?.let(secret),
            deviceName = name,
        )
    }

    private fun tailscale(dto: TailscaleDto, secret: (String) -> SecretRef): ProtocolSettings.Tailscale {
        val url = dto.controlUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { serverUrl(it, "tailscale.controlUrl", "https://headscale.example.com") }
        val key = dto.authKey?.trim()?.takeIf { it.isNotEmpty() }
        if (key != null && key.any(Char::isWhitespace)) fail("tailscale.authKey must not contain spaces")
        val name = dto.deviceName?.trim()?.takeIf { it.isNotEmpty() }
        if (name != null && name.length > 63) fail("tailscale.deviceName must be at most 63 characters")
        return ProtocolSettings.Tailscale(
            controlUrl = url ?: ProtocolSettings.Tailscale.DEFAULT_CONTROL_URL,
            authKeyRef = key?.let(secret),
            deviceName = name,
        )
    }

    private fun zerotier(dto: ZerotierDto): ProtocolSettings.Zerotier {
        val id = dto.networkId?.let(ZerotierIds::networkId) ?: fail("zerotier.networkId must be 16 hex digits, e.g. \"8056c2e21c000001\"")
        dto.moons.firstOrNull { ZerotierIds.moon(it) == null }?.let { fail("zerotier.moons: '$it' is not a world id (10 or 16 hex digits), optionally followed by :seed") }
        val planet = dto.planet?.filterNot(Char::isWhitespace)?.takeIf { it.isNotEmpty() }
        if (planet != null && ZerotierIds.planet(planet) == null) fail("zerotier.planet must be a Base64 planet file")
        return ProtocolSettings.Zerotier(
            networkId = id,
            allowDefault = dto.allowDefault,
            allowGlobal = dto.allowGlobal,
            allowDns = dto.allowDns,
            planet = planet,
            moons = dto.moons.map { it.trim().lowercase() },
        )
    }

    private fun sslVpn(dto: SslVpnDto, secret: (String) -> SecretRef): ProtocolSettings.SslVpn {
        host(dto.server, "sslvpn.server")
        credentials(dto.username, dto.password, "sslvpn")
        dto.serverCertPin?.let {
            if (!ServerCertPin.isValid(it.trim())) fail("sslvpn.serverCertPin must be a complete fingerprint, e.g. \"pin-sha256:<base64>\"")
        }
        val pkcs12 = dto.pkcs12?.let { pkcs12(it, dto.pkcs12Password) }
        if (pkcs12 != null && dto.keyChainAlias != null) fail("sslvpn: use 'pkcs12' or 'keyChainAlias', not both")
        if (pkcs12 == null && dto.pkcs12Password != null) fail("sslvpn: 'pkcs12Password' without 'pkcs12'")
        return ProtocolSettings.SslVpn(
            flavor = ProtocolSettings.SslVpn.Flavor.valueOf(dto.flavor.name),
            server = dto.server.trim(),
            usernameRef = dto.username?.let(secret),
            passwordRef = dto.password?.let(secret),
            group = dto.group,
            clientCert = dto.keyChainAlias?.let { CertRef(required(it, "sslvpn.keyChainAlias")) },
            clientPkcs12Ref = pkcs12?.let(secret),
            clientPkcs12PasswordRef = dto.pkcs12Password?.takeIf { pkcs12 != null && it.isNotEmpty() }?.let(secret),
            serverCertPin = dto.serverCertPin?.trim(),
        )
    }
}

/** The Base64 PKCS#12 file, normalised, once [password] (empty = none) opens it. */
private fun pkcs12(base64: String, password: String?): String {
    val bytes = runCatching { Base64.getMimeDecoder().decode(base64.trim()) }.getOrNull()
        ?.takeIf { it.isNotEmpty() } ?: fail("sslvpn.pkcs12 is not valid Base64")
    runCatching { KeyStore.getInstance("PKCS12").load(ByteArrayInputStream(bytes), password.orEmpty().toCharArray()) }
        .onFailure { fail("sslvpn.pkcs12 does not open: wrong 'pkcs12Password' or not a PKCS#12 file") }
    return Base64.getEncoder().encodeToString(bytes)
}

private fun credentials(username: String?, password: String?, where: String) {
    if ((username == null) != (password == null)) fail("$where: give both 'username' and 'password', or neither")
    if (username?.isBlank() == true) fail("$where.username is empty")
}

private fun host(value: String, where: String) {
    if (value.isBlank() || value.trim().any(Char::isWhitespace)) fail("$where must be a host name, address or URL")
}

/** An http(s) URL with a host; NetBird adds the port (443 for https) when it is left out. */
internal fun serverUrl(text: String, where: String, example: String): String {
    val uri = runCatching { java.net.URI(text) }.getOrNull()
    if (uri == null || uri.scheme?.lowercase() !in setOf("https", "http") || uri.host.isNullOrEmpty()) {
        fail("$where must be an https:// URL, e.g. $example")
    }
    return text
}

private fun required(value: String?, where: String): String = value?.trim()?.takeIf { it.isNotEmpty() } ?: fail("$where is required")

private fun <T> decode(serializer: KSerializer<T>, element: JsonElement, what: String?): T = try {
    json.decodeFromJsonElement(serializer, element)
} catch (e: IllegalArgumentException) { // includes SerializationException
    fail(listOfNotNull(what, describeDecoding(e)).joinToString(": "))
}

/** kotlinx.serialization messages name internal classes: keep only what an admin can act on. */
internal fun describeDecoding(e: Exception): String {
    val message = e.message.orEmpty()
    val first = message.lineSequence().first()
    val path = Regex("""at path: \$\.?(\S*)""").find(message)?.groupValues?.get(1)?.trimEnd('.')?.takeIf { it.isNotEmpty() }
    val text = Regex("""Fields? \[?'?([^\]']+)'?]? (is|are) required""").find(first)?.let { "'${it.groupValues[1]}' is required" }
        ?: Regex("""unknown key '([^']+)'""").find(first)?.let { "unknown setting '${it.groupValues[1]}'" }
        ?: Regex("""does not contain element with name '([^']*)'""").find(first)?.let { "'${it.groupValues[1]}' is not an allowed value" }
        ?: first.substringBefore(" at path").substringBefore(" at offset")
    return if (path != null) "$text (in $path)" else text
}

internal fun fail(message: String): Nothing = throw ProvisioningException(message)
