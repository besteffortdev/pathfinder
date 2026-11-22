package com.example.pathfinder_vpn.config.format

import com.example.pathfinder_vpn.config.parsers.OvpnParser
import com.example.pathfinder_vpn.core.model.CertRef
import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.DnsFilterSettings
import com.example.pathfinder_vpn.core.model.FailoverGroup
import com.example.pathfinder_vpn.core.model.FailoverPolicy
import com.example.pathfinder_vpn.core.model.MemberOrder
import com.example.pathfinder_vpn.core.model.FirewallRule
import com.example.pathfinder_vpn.core.model.HealthCheck
import com.example.pathfinder_vpn.core.model.NetworkOptions
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.ProfileSource
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.ProtocolSettings.Ikev2.Auth
import com.example.pathfinder_vpn.core.model.ProtocolSettings.Ikev2.ServerCa
import com.example.pathfinder_vpn.core.model.RuntimeFailureAction
import com.example.pathfinder_vpn.core.model.SecretRef
import com.example.pathfinder_vpn.core.model.SplitTunnel
import com.example.pathfinder_vpn.core.model.Transport
import com.example.pathfinder_vpn.core.model.mapSecretRefs
import com.fasterxml.jackson.databind.ObjectMapper
import com.networknt.schema.JsonSchemaFactory
import com.networknt.schema.SpecVersion
import java.io.File
import java.time.Instant
import java.util.Base64
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProvisioningWriterTest {
    private val secrets = mutableMapOf<SecretRef, String>()
    private fun secret(value: String) = SecretRef("ref${secrets.size}").also { secrets[it] = value }
    private fun key(fill: Int) = Base64.getEncoder().encodeToString(ByteArray(32) { fill.toByte() })

    private fun profile(id: String, protocol: Protocol, settings: ProtocolSettings, network: NetworkOptions = NetworkOptions(), locked: Boolean = false) =
        Profile(id, "Name $id", protocol, ProfileSource.USER, locked, network, settings, Instant.EPOCH)

    private val ovpn = OvpnParser.parse(
        """
        client
        dev tun
        remote ovpn.example.com 1194 udp
        auth-user-pass
        <ca>
        -----BEGIN CERTIFICATE-----
        CA
        -----END CERTIFICATE-----
        </ca>
        <cert>
        CERT
        </cert>
        <key>
        -----BEGIN PRIVATE KEY-----
        KEY
        -----END PRIVATE KEY-----
        </key>
        <tls-crypt>
        TLSCRYPT
        </tls-crypt>
        """.trimIndent(),
    ).getOrThrow()

    private val profiles = listOf(
        profile(
            "wg", Protocol.WIREGUARD,
            ProtocolSettings.WireGuard(
                secret(key(1)), listOf("10.0.0.2/32", "fd00::2/128"), 51000,
                listOf(ProtocolSettings.WireGuard.Peer(key(2), secret(key(3)), "vpn.example.com:51820", listOf("0.0.0.0/0", "::/0"), 25)),
            ),
            NetworkOptions(listOf("10.0.0.1"), listOf("corp.example.com"), 1380, SplitTunnel(SplitTunnel.AppMode.EXCLUDE, listOf("com.example.bank"), excludedRoutes = listOf("192.168.0.0/16"), allowLan = true)),
        ),
        profile(
            "ovpn", Protocol.OPENVPN,
            ProtocolSettings.OpenVpn(ovpn.config, secret("alice"), secret("pa\"ss"), keyMaterialRef = secret(ovpn.keyMaterial!!)),
        ),
        profile(
            "ike", Protocol.IKEV2,
            ProtocolSettings.Ikev2(
                "ike.example.com", 4500, "ike.example.com", "alice@example.com",
                ServerCa.Pem("-----BEGIN CERTIFICATE-----\nCA\n-----END CERTIFICATE-----"),
                Auth.CertificateAndEap(CertRef("alice-cert"), "alice", secret("eap")),
                ikeProposal = "aes256-sha256-modp2048", mobike = false,
            ),
            NetworkOptions(
                transport = Transport.WebSocket(
                    "wss://relay.example.com/prefix", mode = Transport.WebSocket.Mode.UDP, sni = "cdn.example.net",
                    headers = mapOf("X-Key" to "v"), serverCertPin = "sha256:" + "cd".repeat(32), pingSec = 20,
                    credentialsRef = secret("relay:p:w"),
                ),
            ),
        ),
        profile("psk", Protocol.IKEV2, ProtocolSettings.Ikev2("10.1.1.1", auth = Auth.Psk(secret("shared")))),
        profile(
            "ssl", Protocol.SSL_VPN,
            ProtocolSettings.SslVpn(ProtocolSettings.SslVpn.Flavor.GLOBALPROTECT, "https://gp.example.com/portal", secret("bob"), secret("pw"), "gw1", serverCertPin = "sha256:" + "ab".repeat(32)),
        ),
    )

    private val group = FailoverGroup(
        "auto", "Auto", listOf("wg", "ovpn", "locked"),
        FailoverPolicy(connectTimeoutSec = 20, healthCheck = HealthCheck.Ping("10.0.0.1"), onRuntimeFailure = RuntimeFailureAction.RETRY_SAME, failBack = true, checkIntervalSec = 60, order = MemberOrder.FASTEST),
        ProfileSource.USER, locked = false,
    )

    private val content = ExportContent(
        profiles = profiles + profile("locked", Protocol.IKEV2, ProtocolSettings.Ikev2("h", auth = Auth.Psk(secret("admin"))), locked = true),
        groups = listOf(group, group.copy(id = "admin", locked = true)),
        firewallRules = listOf(
            FirewallRule("no-quic", action = FirewallRule.Action.BLOCK, appPackage = "com.android.chrome", protocol = FirewallRule.L4.UDP, ports = "443", priority = 20),
            FirewallRule("from-file", action = FirewallRule.Action.ALLOW, source = ProfileSource.FILE_IMPORT),
        ),
        dnsFilter = DnsFilterSettings(true, DnsFilterSettings.Mode.LOCAL_BLOCKLIST, blocklistUrls = listOf("https://lists.example.com/hosts"), denylist = listOf("ads.example.net"), blockDoh = true),
        defaultTarget = ConnectTarget.Group("auto"),
        killSwitch = true,
        firewallBlockByDefault = true,
    )

    private fun parse(text: String): ParsedProvisioning {
        var n = 0
        return ProvisioningParser.parse(text, ProfileSource.FILE_IMPORT, Instant.EPOCH) { SecretRef("new${++n}") }.getOrThrow()
    }

    /** Secret refs replaced by the secret itself, so profiles from both sides compare. */
    private fun Profile.resolved(values: Map<SecretRef, String>) = mapSecretRefs { SecretRef(values.getValue(it)) }

    @Test
    fun `an exported file imports back to the same profiles, groups and settings`() {
        val file = ProvisioningWriter.write(content, secrets::get)
        val parsed = parse(file.text)

        assertEquals(emptyList<String>(), parsed.errors)
        assertEquals(listOf("wg", "ovpn", "ike", "psk", "ssl"), parsed.profiles.map { it.profile.id })
        for ((draft, original) in parsed.profiles.zip(profiles)) {
            val back = draft.profile
            assertEquals(original.copy(source = back.source).resolved(secrets), back.resolved(draft.secrets), original.id)
        }
        assertEquals(listOf(group.copy(profileIds = listOf("wg", "ovpn"), source = ProfileSource.FILE_IMPORT)), parsed.groups)
        assertEquals(listOf(content.firewallRules[0].copy(source = ProfileSource.FILE_IMPORT)), parsed.firewallRules)
        assertEquals(content.dnsFilter, parsed.dnsFilter)
        assertEquals(ConnectTarget.Group("auto"), parsed.defaultTarget)
        assertEquals(true, parsed.killSwitch)
        assertEquals(true, parsed.firewallBlockByDefault)
        assertEquals(Triple(5, 1, 1), Triple(file.profiles, file.groups, file.rules))
    }

    @Test
    fun `locked items and items with missing secrets are left out with a note`() {
        val file = ProvisioningWriter.write(content) { ref -> secrets[ref].takeIf { it != "shared" } }
        val parsed = parse(file.text)

        assertEquals(listOf("wg", "ovpn", "ike", "ssl"), parsed.profiles.map { it.profile.id })
        assertEquals(setOf("auto"), parsed.mentionedGroupIds)
        assertTrue("admin" !in file.text && "from-file" !in file.text)
        assertTrue(file.notes.any { "1 locked profile" in it })
        assertTrue(file.notes.any { "'Name psk' was left out" in it })
        assertTrue(file.notes.any { "alice-cert" in it })
    }

    @Test
    fun `the exported file follows the published schema`() {
        val schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
            .getSchema(File("schema/vpn-provisioning.schema.json").readText())
        val text = ProvisioningWriter.write(content, secrets::get).text
        assertEquals(emptySet<Any>(), schema.validate(ObjectMapper().readTree(text)))
    }

    @Test
    fun `a zerotier profile round-trips and notes that the device must be authorized`() {
        val planet = Base64.getEncoder().encodeToString(ByteArray(100) { it.toByte() })
        val zt = profile("zt", Protocol.ZEROTIER, ProtocolSettings.Zerotier("8056c2e21c000001", allowDefault = true, allowDns = false, planet = planet, moons = listOf("deadbeef00")))
        val file = ProvisioningWriter.write(ExportContent(profiles = listOf(zt)), secrets::get)
        val back = parse(file.text).profiles.single().profile
        assertEquals(zt.settings, back.settings)
        assertTrue(file.notes.any { "authorize" in it }, file.notes.toString())
        val schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
            .getSchema(File("schema/vpn-provisioning.schema.json").readText())
        assertEquals(emptySet<Any>(), schema.validate(ObjectMapper().readTree(file.text)))
    }

    @Test
    fun `a group whose profiles were all left out is not written`() {
        val only = ExportContent(profiles = emptyList(), groups = listOf(group), defaultTarget = ConnectTarget.Group("auto"))
        val parsed = parse(ProvisioningWriter.write(only, secrets::get).text)
        assertEquals(emptySet<String>(), parsed.mentionedGroupIds)
        assertEquals(null, parsed.defaultTarget)
    }
}
