package com.pathfinder.vpn.config.format

import com.pathfinder.vpn.core.model.ConnectTarget
import com.pathfinder.vpn.core.model.DnsFilterSettings
import com.pathfinder.vpn.core.model.FailoverPolicy
import com.pathfinder.vpn.core.model.MemberOrder
import com.pathfinder.vpn.core.model.FirewallRule
import com.pathfinder.vpn.core.model.HealthCheck
import com.pathfinder.vpn.core.model.ProfileSource
import com.pathfinder.vpn.core.model.Protocol
import com.pathfinder.vpn.core.model.ProtocolSettings
import com.pathfinder.vpn.core.model.RuntimeFailureAction
import com.pathfinder.vpn.core.model.SecretRef
import com.pathfinder.vpn.core.model.SplitTunnel
import com.pathfinder.vpn.core.model.Transport
import com.fasterxml.jackson.databind.ObjectMapper
import com.networknt.schema.JsonSchemaFactory
import com.networknt.schema.SpecVersion
import java.io.File
import java.time.Instant
import java.util.Base64
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProvisioningParserTest {
    private val example = File("schema/example.vpnconf.json").readText()
    // The docs' example with every key (docs/provisioning-file.md links it).
    private val fullExample = File("../../docs/full-example.vpnconf.json").readText()
    private val key1 = key(1)
    private val key2 = key(2)

    private fun key(fill: Int) = Base64.getEncoder().encodeToString(ByteArray(32) { fill.toByte() })

    private fun parse(text: String): Result<ParsedProvisioning> {
        var n = 0
        return ProvisioningParser.parse(text, ProfileSource.FILE_IMPORT, Instant.EPOCH) { SecretRef("s${++n}") }
    }

    private fun file(vararg profiles: String, mode: String = "merge") =
        """{"format":"vpn-provisioning","version":1,"encryption":{"alg":"none"},"payload":{"mode":"$mode","profiles":[${profiles.joinToString()}]}}"""

    private fun wireGuard(id: String, extra: String = "") =
        """{"id":"$id","name":"$id","protocol":"wireguard"$extra,"wireguard":{"privateKey":"$key1","addresses":["10.0.0.2/32"],"peers":[{"publicKey":"$key2","endpoint":"vpn.example.com:51820","allowedIps":["0.0.0.0/0"]}]}}"""

    @Test
    fun `ids made only of dots are refused, since ids name engine state folders`() {
        val parsed = parse(file(wireGuard(".."), wireGuard("."), wireGuard("a.b"))).getOrThrow()
        assertEquals(listOf("a.b"), parsed.profiles.map { it.profile.id })
        assertEquals(2, parsed.errors.count { "not only dots" in it })
    }

    @Test
    fun `the full example in the docs imports everything without errors or warnings`() {
        val parsed = parse(fullExample).getOrThrow()
        assertEquals(emptyList<String>(), parsed.errors)
        assertEquals(emptyList<String>(), parsed.warnings)
        assertEquals(12, parsed.profiles.size)
        val relay = parsed.profiles[1].profile.network.transport as Transport.WebSocket
        assertEquals("corp-device-cert", relay.clientCertAlias)
        assertEquals(false, relay.maskFrames)
        assertEquals(3, parsed.groups.size)
        assertEquals(5, parsed.firewallRules?.size)
    }

    @Test
    fun `the example file imports every profile and flags what this version ignores`() {
        val parsed = parse(example).getOrThrow()
        assertEquals(emptyList<String>(), parsed.errors)
        assertEquals(
            listOf(Protocol.WIREGUARD, Protocol.WIREGUARD, Protocol.OPENVPN, Protocol.IKEV2, Protocol.IKEV2, Protocol.SSL_VPN, Protocol.NETBIRD, Protocol.TAILSCALE, Protocol.ZEROTIER),
            parsed.profiles.map { it.profile.protocol },
        )
        assertEquals(ConnectTarget.Group("default"), parsed.defaultTarget)
        assertEquals(true, parsed.killSwitch)
        assertEquals(setOf("settings.autoConnectOnBoot is not supported yet and was ignored"), parsed.warnings.toSet())
        assertEquals(
            listOf(
                FirewallRule("block-telemetry", action = FirewallRule.Action.BLOCK, destination = "telemetry.example.com", priority = 10, source = ProfileSource.FILE_IMPORT),
                FirewallRule(
                    "browser-no-quic", action = FirewallRule.Action.BLOCK, appPackage = "com.android.chrome",
                    protocol = FirewallRule.L4.UDP, ports = "443", priority = 20, source = ProfileSource.FILE_IMPORT,
                ),
            ),
            parsed.firewallRules,
        )
        assertEquals(
            DnsFilterSettings(enabled = true, upstream = listOf("https://dns.adguard-dns.com/dns-query"), denylist = listOf("ads.example.net"), blockDoh = true),
            parsed.dnsFilter,
        )
        val ikev2 = { id: String -> parsed.profiles.single { it.profile.id == id }.profile.settings as ProtocolSettings.Ikev2 }
        assertEquals(ProtocolSettings.Ikev2.PostQuantum.PREFER, ikev2("ikev2-hq-cert").postQuantum)
        assertEquals(ProtocolSettings.Ikev2.PostQuantum.OFF, ikev2("ikev2-hq-psk").postQuantum)
        val group = parsed.groups.single()
        assertEquals(listOf("wg-montreal-1", "ovpn-toronto", "ikev2-hq-cert", "ssl-anyconnect"), group.profileIds)
        assertEquals(
            FailoverPolicy(healthCheck = HealthCheck.HttpProbe("https://connectivity.example.com/204"), failBack = true),
            group.policy,
        )
        assertEquals(true, group.locked)

        val first = parsed.profiles[0]
        assertEquals(true, first.profile.locked)
        assertEquals(listOf("10.0.0.1"), first.profile.network.dnsServers)
        assertEquals(1420, first.profile.network.mtu)
        assertEquals(SplitTunnel.AppMode.EXCLUDE, first.profile.network.splitTunnel.appMode)
        val wg = first.profile.settings as ProtocolSettings.WireGuard
        assertEquals(key1, first.secrets[wg.privateKeyRef])

        // Structured WireGuard fields: preshared key goes to the secret store too.
        val second = parsed.profiles[1]
        val peer = (second.profile.settings as ProtocolSettings.WireGuard).peers.single()
        assertEquals(key(3), second.secrets[peer.presharedKeyRef])
        assertEquals(25, peer.persistentKeepalive)

        // Passwords and PSKs never stay in the profile itself.
        val ovpn = parsed.profiles[2]
        assertEquals(setOf("jdoe", "secret"), ovpn.secrets.values.toSet())
        assertEquals(setOf("secret"), parsed.profiles[4].secrets.values.toSet())
    }

    @Test
    fun `one bad profile does not block the others`() {
        val parsed = parse(
            file(
                wireGuard("good"),
                wireGuard("good"),
                """{"id":"bad id","name":"x","protocol":"wireguard","wireguardConf":""}""",
                """{"id":"mixed","name":"x","protocol":"openvpn","openvpn":{"config":"client"},"ikev2":{"server":"h","auth":{"type":"psk","psk":"p"}}}""",
                """{"id":"psk","name":"x","protocol":"ikev2","ikev2":{"server":"h","auth":{"type":"psk"}}}""",
                """{"id":"typo","name":"x","protocol":"openvpn","openvpn":{"config":"client","usrname":"u"}}""",
                """{"name":"no id","protocol":"sslvpn","sslvpn":{"flavor":"anyconnect","server":"h"}}""",
                """{"id":"conf","name":"x","protocol":"wireguard","wireguardConf":"[Interface]\nPrivateKey = short"}""",
                wireGuard("ws-url", ""","network":{"transport":{"type":"websocket","url":"https://relay"}}"""),
                """{"id":"ws-ssl","name":"y","protocol":"sslvpn","network":{"transport":{"type":"websocket","url":"wss://relay"}},"sslvpn":{"flavor":"anyconnect","server":"h"}}""",
                wireGuard("ws-type", ""","network":{"transport":{"type":"quic","url":"wss://relay"}}"""),
                wireGuard("ws-half", ""","network":{"transport":{"type":"websocket","url":"wss://relay","username":"u"}}"""),
                wireGuard("ws-ok", ""","network":{"transport":{"type":"websocket","url":"wss://relay/p","mode":"tcp","username":"u","password":"p:w"}}"""),
            ),
        ).getOrThrow()

        assertEquals(listOf("good", "ws-ok"), parsed.profiles.map { it.profile.id })
        val relayed = parsed.profiles[1]
        val transport = relayed.profile.network.transport as Transport.WebSocket
        assertEquals(Transport.WebSocket("wss://relay/p", mode = Transport.WebSocket.Mode.TCP, credentialsRef = transport.credentialsRef), transport)
        assertEquals("u:p:w", relayed.secrets[transport.credentialsRef!!])
        assertEquals(setOf("good", "bad id", "mixed", "psk", "typo", "conf", "ws-url", "ws-ssl", "ws-type", "ws-half", "ws-ok"), parsed.mentionedIds)
        val expected = listOf(
            "Profile 'good': an earlier profile in this file has the same id",
            "Profile 'bad id': 'id' may only use letters, digits, '.', '_' and '-' (at most 64), and not only dots",
            "Profile 'mixed': has 'ikev2' settings but 'protocol' is \"openvpn\"",
            "Profile 'psk': ikev2.auth.psk (for \"psk\") is required",
            "Profile 'typo': unknown setting 'usrname'",
            "profiles[6]: 'id' is required",
            "Profile 'conf': WireGuard settings: At least one [Peer] section is required",
            "Profile 'ws-url': network.transport: The WebSocket URL must start with ws:// or wss://",
            "Profile 'ws-ssl': network.transport: SSL VPN can't go over a WebSocket",
            "Profile 'ws-type': network.transport.type must be \"websocket\"",
            "Profile 'ws-half': network.transport needs both 'username' and 'password', or neither",
        )
        expected.zip(parsed.errors).forEach { (want, got) -> assertTrue(got.startsWith(want), "expected '$want', got '$got'") }
        assertEquals(expected.size, parsed.errors.size)
    }

    @Test
    fun `whole-file problems fail the import`() {
        fun error(text: String) = parse(text).exceptionOrNull()?.message.orEmpty()
        assertTrue(error("{not json").startsWith("Not valid JSON"))
        assertEquals("Not a provisioning file: 'format' must be \"vpn-provisioning\"", error(file().replace("vpn-provisioning", "other")))
        assertEquals("Version 2 files need a newer app; this one reads version 1", error(file().replace("\"version\":1", "\"version\":2")))
        assertEquals(
            "Encryption 'HPKE' is not supported by this version of the app",
            error(file().replace("\"alg\":\"none\"", "\"alg\":\"HPKE\"")),
        )
        assertTrue(error(file().replace("\"profiles\"", "\"profile\"")).startsWith("payload: unknown setting 'profile'"))
    }

    @Test
    fun `replace mode, defaults and secret refs`() {
        val parsed = parse(file(wireGuard("a", ""","locked":false"""), mode = "replace")).getOrThrow()
        assertEquals(ImportMode.REPLACE, parsed.mode)
        assertEquals(false, parsed.profiles.single().profile.locked)
        assertEquals(setOf(SecretRef("s1")), parsed.profiles.single().secrets.keys)
        assertEquals(ProfileSource.FILE_IMPORT, parsed.profiles.single().profile.source)
    }

    @Test
    fun `openvpn key material and inline credentials go to the secret store`() {
        fun ovpn(id: String, config: String, extra: String = "") =
            """{"id":"$id","name":"$id","protocol":"openvpn","openvpn":{"config":"$config"$extra}}"""
        val base = "client\\ndev tun\\nremote h 443 tcp\\nremote-cert-tls server\\n"
        val parsed = parse(
            file(
                ovpn("inline", base + "up x.sh\\n<auth-user-pass>\\njdoe\\npw\\n</auth-user-pass>\\n<cert>\\nC\\n</cert>\\n<key>\\nK\\n</key>"),
                ovpn("ask", base + "auth-user-pass", ""","keyChainAlias":"corp""""),
                ovpn("file", base + "ca ca.crt"),
                ovpn("nocert", base),
                ovpn("unused", base + "<cert>\\nC\\n</cert>\\n<key>\\nK\\n</key>", ""","username":"u","password":"p""""),
            ),
        ).getOrThrow()
        assertEquals(listOf("inline", "ask"), parsed.profiles.map { it.profile.id })
        val inline = parsed.profiles[0]
        val settings = inline.profile.settings as ProtocolSettings.OpenVpn
        assertEquals("client\ndev tun\nremote h 443 tcp\nremote-cert-tls server\n<cert>\nC\n</cert>\nauth-user-pass\n", settings.ovpnConfig)
        assertEquals("jdoe", inline.secrets[settings.usernameRef])
        assertEquals("pw", inline.secrets[settings.passwordRef])
        assertEquals("<key>\nK\n</key>\n", inline.secrets[settings.keyMaterialRef])
        val ask = parsed.profiles[1].profile.settings as ProtocolSettings.OpenVpn
        assertEquals(null, ask.usernameRef)
        assertEquals("corp", ask.clientCert?.keyChainAlias)
        assertEquals(
            listOf("Profile 'inline': Ignored 'up': scripts cannot run on Android", "Profile 'ask': the user will be asked for a username and password"),
            parsed.warnings,
        )
        assertEquals(
            listOf(
                "Profile 'file': openvpn.config: 'ca ca.crt' points to a separate file: paste the file into the .ovpn as <ca>...</ca>",
                "Profile 'nocert': openvpn: the configuration has no client certificate, add 'keyChainAlias' or credentials",
                "Profile 'unused': openvpn: 'username' and 'password' need an 'auth-user-pass' line in the configuration",
            ),
            parsed.errors,
        )
    }

    @Test
    fun `an sslvpn PKCS#12 certificate is checked against its password and stored as a secret`() {
        val store = java.io.ByteArrayOutputStream().also { out ->
            java.security.KeyStore.getInstance("PKCS12").apply { load(null, null) }.store(out, "pw".toCharArray())
        }.toByteArray()
        val p12 = Base64.getEncoder().encodeToString(store)
        fun ssl(id: String, extra: String) =
            """{"id":"$id","name":"$id","protocol":"sslvpn","sslvpn":{"flavor":"anyconnect","server":"h"$extra}}"""
        val parsed = parse(
            file(
                ssl("ok", ""","pkcs12":"$p12","pkcs12Password":"pw""""),
                ssl("wrong", ""","pkcs12":"$p12","pkcs12Password":"nope""""),
                ssl("garbage", ""","pkcs12":"%%%""""),
                ssl("both", ""","pkcs12":"$p12","pkcs12Password":"pw","keyChainAlias":"corp""""),
            ),
        ).getOrThrow()
        val ok = parsed.profiles.single()
        val settings = ok.profile.settings as ProtocolSettings.SslVpn
        assertEquals(p12, ok.secrets[settings.clientPkcs12Ref])
        assertEquals("pw", ok.secrets[settings.clientPkcs12PasswordRef])
        assertEquals(
            listOf(
                "Profile 'wrong': sslvpn.pkcs12 does not open: wrong 'pkcs12Password' or not a PKCS#12 file",
                "Profile 'garbage': sslvpn.pkcs12 is not valid Base64",
                "Profile 'both': sslvpn: use 'pkcs12' or 'keyChainAlias', not both",
            ),
            parsed.errors,
        )
    }

    @Test
    fun `netbird profiles default to the cloud and keep the setup key secret`() {
        val parsed = parse(
            file(
                """{"id":"cloud","name":"cloud","protocol":"netbird"}""",
                """{"id":"own","name":"own","protocol":"netbird","netbird":{"managementUrl":"https://nb.example.com","setupKey":"KEY-1","deviceName":"phone"}}""",
                """{"id":"bad-url","name":"b","protocol":"netbird","netbird":{"managementUrl":"nb.example.com"}}""",
                """{"id":"bad-key","name":"b","protocol":"netbird","netbird":{"setupKey":"a b"}}""",
            ),
        ).getOrThrow()
        val settings = parsed.profiles.associate { it.profile.id to it.profile.settings as ProtocolSettings.Netbird }
        assertEquals(ProtocolSettings.Netbird(), settings["cloud"])
        assertEquals(ProtocolSettings.Netbird("https://nb.example.com", SecretRef("s1"), "phone"), settings["own"])
        assertEquals(mapOf(SecretRef("s1") to "KEY-1"), parsed.profiles.single { it.profile.id == "own" }.secrets)
        assertEquals(setOf("cloud", "own"), settings.keys)
        assertEquals(2, parsed.errors.size)
    }

    @Test
    fun `tailscale profiles default to tailscale and keep the auth key secret`() {
        val parsed = parse(
            file(
                """{"id":"cloud","name":"cloud","protocol":"tailscale"}""",
                """{"id":"own","name":"own","protocol":"tailscale","tailscale":{"controlUrl":"https://hs.example.com","authKey":"KEY-1","deviceName":"phone"}}""",
                """{"id":"bad-url","name":"b","protocol":"tailscale","tailscale":{"controlUrl":"hs.example.com"}}""",
                """{"id":"bad-key","name":"b","protocol":"tailscale","tailscale":{"authKey":"a b"}}""",
                """{"id":"mixed","name":"b","protocol":"tailscale","netbird":{}}""",
            ),
        ).getOrThrow()
        val settings = parsed.profiles.associate { it.profile.id to it.profile.settings as ProtocolSettings.Tailscale }
        assertEquals(ProtocolSettings.Tailscale(), settings["cloud"])
        assertEquals(ProtocolSettings.Tailscale("https://hs.example.com", SecretRef("s1"), "phone"), settings["own"])
        assertEquals(mapOf(SecretRef("s1") to "KEY-1"), parsed.profiles.single { it.profile.id == "own" }.secrets)
        assertEquals(setOf("cloud", "own"), settings.keys)
        assertEquals(3, parsed.errors.size)
    }

    @Test
    fun `zerotier profiles need a network id and check their moons and planet`() {
        val parsed = parse(
            file(
                """{"id":"zt","name":"zt","protocol":"zerotier","zerotier":{"networkId":"8056C2E21C000001","allowDefault":true,"moons":["DEADBEEF00:0102030405"]}}""",
                """{"id":"no-block","name":"b","protocol":"zerotier"}""",
                """{"id":"short","name":"b","protocol":"zerotier","zerotier":{"networkId":"8056c2e21c"}}""",
                """{"id":"bad-moon","name":"b","protocol":"zerotier","zerotier":{"networkId":"8056c2e21c000001","moons":["moon"]}}""",
                """{"id":"bad-planet","name":"b","protocol":"zerotier","zerotier":{"networkId":"8056c2e21c000001","planet":"!!"}}""",
                """{"id":"mixed","name":"b","protocol":"zerotier","zerotier":{"networkId":"8056c2e21c000001"},"tailscale":{}}""",
            ),
        ).getOrThrow()
        val zt = parsed.profiles.single().profile.settings as ProtocolSettings.Zerotier
        assertEquals(ProtocolSettings.Zerotier("8056c2e21c000001", allowDefault = true, moons = listOf("deadbeef00:0102030405")), zt)
        assertEquals(5, parsed.errors.size)
    }

    @Test
    fun `the published schema accepts the example and rejects what the parser rejects`() {
        val schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
            .getSchema(File("schema/vpn-provisioning.schema.json").readText())
        val mapper = ObjectMapper()
        fun violations(text: String) = schema.validate(mapper.readTree(text))

        assertEquals(emptySet<Any>(), violations(example))
        assertEquals(emptySet<Any>(), violations(fullExample))
        assertEquals(emptySet<Any>(), violations(file(wireGuard("a"))))
        assertTrue(violations(file("""{"id":"x","name":"x","protocol":"ikev2","ikev2":{"server":"h","auth":{"type":"psk"}}}""")).isNotEmpty())
        assertTrue(violations(file("""{"id":"x","name":"x","protocol":"openvpn","openvpn":{"config":"c","usrname":"u"}}""")).isNotEmpty())
        assertTrue(violations(file("""{"id":"x","name":"x","protocol":"wireguard"}""")).isNotEmpty())
        assertEquals(emptySet<Any>(), violations(file("""{"id":"x","name":"x","protocol":"netbird"}""")))
        assertTrue(violations(file("""{"id":"x","name":"x","protocol":"netbird","netbird":{"setupKey":"a b"}}""")).isNotEmpty())
        assertEquals(emptySet<Any>(), violations(file("""{"id":"x","name":"x","protocol":"tailscale"}""")))
        assertTrue(violations(file("""{"id":"x","name":"x","protocol":"tailscale","tailscale":{"authKey":"a b"}}""")).isNotEmpty())
        assertTrue(violations(file("""{"id":"x","name":"x","protocol":"tailscale","netbird":{}}""")).isNotEmpty())
        assertEquals(emptySet<Any>(), violations(file("""{"id":"x","name":"x","protocol":"zerotier","zerotier":{"networkId":"8056c2e21c000001"}}""")))
        assertTrue(violations(file("""{"id":"x","name":"x","protocol":"zerotier"}""")).isNotEmpty())
        assertTrue(violations(file("""{"id":"x","name":"x","protocol":"zerotier","zerotier":{"networkId":"8056c2e21c"}}""")).isNotEmpty())
    }

    @Test
    fun `bad firewall rules and DNS filters are reported without rejecting the file`() {
        fun payload(json: String) = """{"format":"vpn-provisioning","version":1,"encryption":{"alg":"none"},"payload":{$json}}"""
        val parsed = parse(
            payload(
                """"profiles":[${wireGuard("a")}],"firewallRules":[{"id":"ok","action":"allow","destination":"10.0.0.0/8","ports":"80, 443"},""" +
                    """{"id":"icmp","action":"block","protocol":"icmp","ports":"1"},{"id":"cidr","action":"block","destination":"10.0.0.0/33"},""" +
                    """{"id":"ok","action":"block"},{"id":"x","action":"drop"}],"dnsFilter":{"upstream":["dns.example.com"]}""",
            ),
        ).getOrThrow()
        assertEquals(1, parsed.profiles.size)
        assertEquals(listOf("ok"), parsed.firewallRules?.map { it.id })
        assertEquals(null, parsed.dnsFilter)
        assertEquals(
            listOf(
                "Firewall rule 'icmp': ICMP has no ports",
                "Firewall rule 'cidr': '10.0.0.0/33' is not an IP address, CIDR or host name",
                "Firewall rule 'ok': an earlier rule has the same id",
                "Firewall rule 'x': 'drop' is not an allowed value",
                "dnsFilter.upstream: 'dns.example.com' is neither an IP address nor an https:// URL",
            ),
            parsed.errors,
        )
        // An empty list is "no rules from files", absent is "leave them".
        assertEquals(emptyList<FirewallRule>(), parse(payload(""""firewallRules":[]""")).getOrThrow().firewallRules)
        assertEquals(null, parse(payload(""""profiles":[]""")).getOrThrow().firewallRules)
        assertEquals(true, parse(payload(""""firewallDefault":"block"""")).getOrThrow().firewallBlockByDefault)
        assertEquals(false, parse(payload(""""firewallDefault":"allow"""")).getOrThrow().firewallBlockByDefault)
        assertEquals(null, parse(payload(""""profiles":[]""")).getOrThrow().firewallBlockByDefault)
        assertEquals(
            ParsedRules(emptyList(), listOf("firewall_rules must be a JSON array of rules")),
            FilterParsing.parseRules("{}", ProfileSource.MANAGED_CONFIG),
        )
    }

    @Test
    fun `ping check and check timing`() {
        val file = """{"format":"vpn-provisioning","version":1,"encryption":{"alg":"none"},"payload":{"failoverGroups":[""" +
            """{"id":"g","name":"G","profiles":["a"],"policy":{"healthCheck":{"type":"ping","hostname":"192.168.1.1"},"checkIntervalSec":5,"failuresBeforeLost":1}},""" +
            """{"id":"fast","name":"Fast","profiles":["a"],"policy":{"checkIntervalSec":1}}]}}"""
        val parsed = parse(file).getOrThrow()
        assertEquals(
            FailoverPolicy(healthCheck = HealthCheck.Ping("192.168.1.1"), checkIntervalSec = 5, failuresBeforeLost = 1),
            parsed.groups.single().policy,
        )
        assertEquals(listOf("Failover group 'fast': policy.checkIntervalSec must be from 5 to 3600"), parsed.errors)
    }

    @Test
    fun `failover groups are validated one by one`() {
        fun group(json: String) =
            """{"format":"vpn-provisioning","version":1,"encryption":{"alg":"none"},"payload":{"failoverGroups":[$json],"settings":{"defaultConnectTarget":"group:auto"}}}"""
        val parsed = parse(
            group(
                """{"id":"auto","name":"Auto","profiles":["a","b"],"locked":false,"policy":{"healthCheck":{"type":"dns","hostname":"intranet.example.com"},"onRuntimeFailure":"retry_same","loop":false,"order":"fastest"}},""" +
                    """{"id":"bad","name":"Bad","profiles":["a","a"]},{"id":"slow","name":"Slow","profiles":["a"],"policy":{"connectTimeoutSec":0}}""",
            ),
        ).getOrThrow()
        val auto = parsed.groups.single()
        assertEquals(listOf("a", "b"), auto.profileIds)
        assertEquals(false, auto.locked)
        assertEquals(FailoverPolicy(healthCheck = HealthCheck.DnsProbe("intranet.example.com"), onRuntimeFailure = RuntimeFailureAction.RETRY_SAME, loop = false, order = MemberOrder.FASTEST), auto.policy)
        assertEquals(setOf("auto", "bad", "slow"), parsed.mentionedGroupIds)
        assertEquals(ConnectTarget.Group("auto"), parsed.defaultTarget)
        assertEquals(
            listOf(
                "Failover group 'bad': 'profiles' names a profile twice",
                "Failover group 'slow': policy.connectTimeoutSec must be from 1 to 300",
            ),
            parsed.errors,
        )
    }

    @Test
    fun `a name used earlier in the file is left out, across profiles and groups`() {
        val file = """{"format":"vpn-provisioning","version":1,"encryption":{"alg":"none"},"payload":{"profiles":[""" +
            wireGuard("a", ""","name":"Office"""").replace(""""name":"a",""", "") + "," +
            wireGuard("b", ""","name":" office """").replace(""""name":"b",""", "") + "," + wireGuard("c") +
            """],"failoverGroups":[{"id":"g","name":"C","profiles":["a"]},{"id":"h","name":"Office HQ","profiles":["a"]}],""" +
            """"settings":{"defaultConnectTarget":"office hq"}}}"""
        val parsed = parse(file).getOrThrow()
        assertEquals(listOf("a", "c"), parsed.profiles.map { it.profile.id })
        assertEquals(listOf("h"), parsed.groups.map { it.id })
        assertEquals(listOf("office", "C"), parsed.duplicateNames)
        assertEquals(
            listOf(
                "Profile 'b': an earlier profile or group in this file is also called 'office', so this one was ignored",
                "Failover group 'g': an earlier profile or group in this file is also called 'C', so this one was ignored",
            ),
            parsed.errors,
        )
        // Left out, but still mentioned: replace mode does not delete what they replace.
        assertEquals(setOf("a", "b", "c"), parsed.mentionedIds)
        assertEquals(ConnectTarget.Group("h"), parsed.defaultTarget)
        assertEquals("Leaves out later profiles or groups with a name used earlier in the file: office, C", ProvisioningSummary.describe(parsed)[2])
    }
}
