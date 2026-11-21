package com.example.pathfinder_vpn.config.managed

import com.example.pathfinder_vpn.core.model.AppIcon
import com.example.pathfinder_vpn.core.model.AppLockMode
import com.example.pathfinder_vpn.core.model.DnsFilterMode
import com.example.pathfinder_vpn.core.model.FirewallRule
import com.example.pathfinder_vpn.core.model.KillSwitchMode
import com.example.pathfinder_vpn.core.model.ManagedPolicy
import com.example.pathfinder_vpn.core.model.ProfileSource
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.core.model.SplitTunnel
import com.example.pathfinder_vpn.core.model.ThemeMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PolicyParserTest {
    @Test
    fun `no managed configuration means no policy`() {
        val parsed = PolicyParser.parse(emptyMap())
        assertEquals(ParsedPolicy(ManagedPolicy()), parsed)
        assertEquals(false, parsed.policy.isManaged)
    }

    @Test
    fun `reads the encryption keys and reports one that is not an X25519 key`() {
        val key = com.example.pathfinder_vpn.config.format.ProvisioningKeys.generate().privatePem
        val parsed = PolicyParser.parse(mapOf("provisioning_decryption_key" to key, "provisioning_require_encryption" to true))
        assertEquals(ManagedPolicy(provisioningDecryptionKey = key.trim(), requireEncryptedFiles = true), parsed.policy)
        assertEquals(emptyList<String>(), parsed.problems)
        val bad = PolicyParser.parse(mapOf("provisioning_decryption_key" to "-----BEGIN PUBLIC KEY-----\nAAAA\n-----END PUBLIC KEY-----"))
        assertEquals(1, bad.problems.size)
        // Kept, so encrypted files fail with that reason rather than waiting for a key.
        assertEquals(true, bad.policy.provisioningDecryptionKey != null)
    }

    @Test
    fun `reads every key`() {
        val parsed = PolicyParser.parse(
            mapOf(
                "provisioning_payload" to " {\"format\":\"vpn-provisioning\"} ",
                "provisioning_directory" to "/storage/emulated/0/Corp/Vpn",
                "delete_after_import" to false,
                "default_connect_target" to "group:auto",
                "auto_connect_on_boot" to true,
                "allow_user_profiles" to false,
                "allow_profile_switch" to false,
                "allow_user_disconnect" to false,
                "allowed_protocols" to arrayOf("wireguard", "ikev2"),
                "theme" to "dark",
                "kill_switch" to "on_locked",
                "block_on_stop" to "on",
                "split_tunnel_app_mode" to "exclude",
                "split_tunnel_packages" to "com.bank.app, com.example.tv\ncom.example.games",
                "excluded_routes" to "192.168.0.0/16; fd00::/8",
                "allow_lan" to true,
                "health_check_url" to "https://intranet.example.com/204",
                "failover_connect_timeout_sec" to 20,
                "app_icon" to "calculator",
                "hide_launcher_icon" to "hide",
                "app_lock" to "changes",
                "auto_connect_untrusted_wifi" to "on",
                "auto_connect_mobile_data" to "off",
                "disconnect_on_trusted_wifi" to "on",
                "trusted_wifi_ssids" to "Office WLAN, Home\nGuest, network",
                "dns_filter_mode" to "local",
                "dns_block_doh" to "on",
                "dns_filter_upstream" to "1.1.1.2, 2606:4700:4700::1112",
                "dns_blocklist_urls" to "https://lists.example.com/hosts.txt",
                "firewall_rules" to """[{"id":"t","action":"block","destination":"telemetry.example.com"}]""",
                "firewall_default" to "block",
            ),
        )
        val expected = ManagedPolicy(
            provisioningPayload = "{\"format\":\"vpn-provisioning\"}",
            provisioningDirectory = "/storage/emulated/0/Corp/Vpn",
            deleteAfterImport = false,
            defaultTargetRef = "group:auto",
            autoConnectOnBoot = true,
            allowUserProfiles = false,
            allowProfileSwitch = false,
            allowUserDisconnect = false,
            allowedProtocols = setOf(Protocol.WIREGUARD, Protocol.IKEV2),
            theme = ThemeMode.DARK,
            killSwitch = KillSwitchMode.ON_LOCKED,
            blockOnStop = true,
            splitTunnelAppMode = SplitTunnel.AppMode.EXCLUDE,
            splitTunnelPackages = listOf("com.bank.app", "com.example.tv", "com.example.games"),
            excludedRoutes = listOf("192.168.0.0/16", "fd00::/8"),
            allowLan = true,
            healthCheckUrl = "https://intranet.example.com/204",
            failoverConnectTimeoutSec = 20,
            appIcon = AppIcon.CALCULATOR,
            hideLauncherIcon = true,
            appLock = AppLockMode.CHANGES,
            autoConnectUntrustedWifi = true,
            autoConnectMobileData = false,
            disconnectOnTrustedWifi = true,
            trustedWifiSsids = listOf("Office WLAN", "Home", "Guest", "network"),
            dnsFilterMode = DnsFilterMode.LOCAL,
            dnsBlockDoh = true,
            dnsFilterUpstream = listOf("1.1.1.2", "2606:4700:4700::1112"),
            dnsBlocklistUrls = listOf("https://lists.example.com/hosts.txt"),
            firewallBlockByDefault = true,
            firewallRules = listOf(
                FirewallRule("t", action = FirewallRule.Action.BLOCK, destination = "telemetry.example.com", source = ProfileSource.MANAGED_CONFIG),
            ),
        )
        assertEquals(ParsedPolicy(expected), parsed)
    }

    @Test
    fun `the declared defaults lock nothing but file deletion`() {
        // Some MDMs send every key with its app_restrictions.xml default.
        val parsed = PolicyParser.parse(
            mapOf(
                "provisioning_payload" to "",
                "delete_after_import" to true,
                "auto_connect_on_boot" to false,
                "allow_user_profiles" to true,
                "allow_profile_switch" to true,
                "allow_user_disconnect" to true,
                "allowed_protocols" to emptyArray<String>(),
                "theme" to "user",
                "kill_switch" to "user",
                "block_on_stop" to "user",
                "split_tunnel_app_mode" to "user",
                "split_tunnel_packages" to "",
                "excluded_routes" to "",
                "allow_lan" to false,
                "failover_connect_timeout_sec" to 0,
                "app_icon" to "user",
                "hide_launcher_icon" to "user",
                "app_lock" to "user",
                "auto_connect_untrusted_wifi" to "user",
                "auto_connect_mobile_data" to "user",
                "disconnect_on_trusted_wifi" to "user",
                "trusted_wifi_ssids" to "",
                "dns_filter_mode" to "user",
                "dns_block_doh" to "user",
                "dns_filter_upstream" to "",
                "dns_blocklist_urls" to "",
                "firewall_rules" to "",
            ),
        )
        assertEquals(ParsedPolicy(ManagedPolicy(deleteAfterImport = true)), parsed)
    }

    @Test
    fun `bad values are ignored and reported`() {
        val parsed = PolicyParser.parse(
            mapOf(
                "provisioning_payload" to "   ",
                "provisioning_directory" to "Documents/Vpn",
                "allow_user_profiles" to "false",
                "default_connect_target" to " Head office ", // a bare name is fine
                "allowed_protocols" to arrayOf("pptp"),
                "theme" to "blue",
                "kill_switch" to "always",
                "split_tunnel_packages" to "com.ok.app not-a-package",
                "excluded_routes" to "10.0.0.0/8 lan",
                "health_check_url" to "ftp://x",
                "failover_connect_timeout_sec" to 400,
                "app_icon" to "clock",
                "app_lock" to "always",
                "trusted_wifi_ssids" to "ok, this-name-is-much-longer-than-32-bytes",
                "dns_filter_upstream" to "http://dns.example.com",
                "firewall_rules" to """[{"id":"p","action":"block","ports":"0"}]""",
            ),
        )
        assertEquals(
            ManagedPolicy(
                defaultTargetRef = "Head office",
                splitTunnelPackages = listOf("com.ok.app"),
                excludedRoutes = listOf("10.0.0.0/8"),
                trustedWifiSsids = listOf("ok"),
            ),
            parsed.policy,
        )
        assertEquals(
            listOf(
                "allow_user_profiles must be true or false",
                "provisioning_directory must be an absolute path",
                "allowed_protocols: unknown protocol 'pptp'",
                "theme: unknown value 'blue'",
                "kill_switch: unknown value 'always'",
                "split_tunnel_packages: 'not-a-package' is not a package name",
                "excluded_routes: 'lan' is not a CIDR route",
                "health_check_url must be an http:// or https:// URL",
                "failover_connect_timeout_sec must be from 1 to 300",
                "app_icon: unknown value 'clock'",
                "app_lock: unknown value 'always'",
                "trusted_wifi_ssids: 'this-name-is-much-longer-than-32-bytes' is longer than 32 bytes",
                "dns_filter_upstream: 'http://dns.example.com' is not an IP address or https:// URL",
                "firewall_rules: Firewall rule 'p': '0' is not a port, a range like 8000-8100, or a list of them",
            ).sorted(),
            parsed.problems.sorted(),
        )
    }
}
