package com.example.pathfinder_vpn.config.managed

import com.example.pathfinder_vpn.core.model.ManagedPolicy
import com.example.pathfinder_vpn.core.model.Protocol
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
    fun `reads every key`() {
        val parsed = PolicyParser.parse(
            mapOf(
                "provisioning_payload" to " {\"format\":\"vpn-provisioning\"} ",
                "provisioning_directory" to "/storage/emulated/0/Corp/Vpn",
                "delete_after_import" to false,
                "default_connect_target" to "profile:wg-1",
                "auto_connect_on_boot" to true,
                "allow_user_profiles" to false,
                "allow_profile_switch" to false,
                "allow_user_disconnect" to false,
                "allowed_protocols" to arrayOf("wireguard", "ikev2"),
                "theme" to "dark",
            ),
        )
        val expected = ManagedPolicy(
            provisioningPayload = "{\"format\":\"vpn-provisioning\"}",
            provisioningDirectory = "/storage/emulated/0/Corp/Vpn",
            deleteAfterImport = false,
            defaultProfileId = "wg-1",
            autoConnectOnBoot = true,
            allowUserProfiles = false,
            allowProfileSwitch = false,
            allowUserDisconnect = false,
            allowedProtocols = setOf(Protocol.WIREGUARD, Protocol.IKEV2),
            theme = ThemeMode.DARK,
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
                "default_connect_target" to "group:auto",
                "allowed_protocols" to arrayOf("pptp"),
                "theme" to "blue",
            ),
        )
        assertEquals(ManagedPolicy(), parsed.policy)
        assertEquals(
            listOf(
                "allow_user_profiles must be true or false",
                "default_connect_target: failover groups are not supported yet",
                "provisioning_directory must be an absolute path",
                "allowed_protocols: unknown protocol 'pptp'",
                "theme: unknown value 'blue'",
            ).sorted(),
            parsed.problems.sorted(),
        )
    }
}
