package com.example.pathfinder_vpn.core.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class NetworkRulesTest {
    private val rules = NetworkRules(untrustedWifi = true, disconnectOnTrusted = true, trustedSsids = listOf("Home", "Office WLAN"))

    @Test
    fun `untrusted Wi-Fi connects and trusted Wi-Fi disconnects`() {
        assertEquals(RuleAction.CONNECT, rules.decide(UnderlyingNetwork.Wifi("Cafe")))
        assertEquals(RuleAction.DISCONNECT, rules.decide(UnderlyingNetwork.Wifi("Office WLAN")))
        assertEquals(RuleAction.NONE, rules.copy(disconnectOnTrusted = false).decide(UnderlyingNetwork.Wifi("Home")))
        // Names are compared exactly.
        assertEquals(RuleAction.CONNECT, rules.decide(UnderlyingNetwork.Wifi("home")))
    }

    @Test
    fun `a hidden Wi-Fi name counts as untrusted and never disconnects`() {
        assertEquals(RuleAction.CONNECT, rules.decide(UnderlyingNetwork.Wifi(null)))
        assertEquals(RuleAction.NONE, rules.copy(untrustedWifi = false).decide(UnderlyingNetwork.Wifi(null)))
    }

    @Test
    fun `mobile data follows its own switch, other networks never act`() {
        assertEquals(RuleAction.NONE, rules.decide(UnderlyingNetwork.Mobile))
        assertEquals(RuleAction.CONNECT, rules.copy(mobileData = true).decide(UnderlyingNetwork.Mobile))
        assertEquals(RuleAction.NONE, rules.copy(mobileData = true).decide(UnderlyingNetwork.Other))
        assertEquals(RuleAction.NONE, rules.decide(UnderlyingNetwork.None))
    }

    @Test
    fun `managed keys replace the user's rules one by one`() {
        val settings = AppSettings(networkRules = NetworkRules(untrustedWifi = true, trustedSsids = listOf("Mine")))
        val policy = ManagedPolicy(autoConnectMobileData = true, trustedWifiSsids = listOf("Corp"))
        assertEquals(
            NetworkRules(untrustedWifi = true, mobileData = true, trustedSsids = listOf("Corp")),
            effectiveNetworkRules(settings, policy),
        )
        assertEquals(NetworkRules(untrustedWifi = false, trustedSsids = listOf("Mine")), effectiveNetworkRules(settings, ManagedPolicy(autoConnectUntrustedWifi = false)))
    }

    @Test
    fun `SSIDs lose Android's quotes, and the hidden name is null`() {
        assertEquals("Home", normalizeSsid("\"Home\""))
        assertEquals("deadbeef", normalizeSsid("deadbeef"))
        assertNull(normalizeSsid("<unknown ssid>"))
        assertNull(normalizeSsid(null))
    }
}
