package com.example.pathfinder_vpn.widget

import com.example.pathfinder_vpn.core.model.AppSettings
import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.FailoverGroup
import com.example.pathfinder_vpn.core.model.FailoverPolicy
import com.example.pathfinder_vpn.core.model.ManagedPolicy
import com.example.pathfinder_vpn.core.model.NetworkOptions
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.ProfileSource
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.TunnelState
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WidgetStateTest {
    init { TestStrings.install(R.string::class.java) }

    private val wg = profile("wg", "Home WG", Protocol.WIREGUARD)
    private val ovpn = profile("ovpn", "Office", Protocol.OPENVPN)
    private val group = FailoverGroup("auto", "Auto", listOf("ovpn", "wg"), FailoverPolicy(), ProfileSource.USER, locked = false)

    @Test
    fun `off shows the selected profile and every target`() {
        val state = widgetState(TunnelState.Disconnected, listOf(wg, ovpn), listOf(group), AppSettings(defaultTarget = ConnectTarget.Single("ovpn")), ManagedPolicy())
        assertEquals(WidgetStatus.OFF, state.status)
        assertEquals("Office", state.name)
        assertEquals("profile:ovpn", state.currentKey)
        assertEquals(listOf("group:auto", "profile:wg", "profile:ovpn"), state.items.map { it.key })
        assertEquals("WireGuard", state.items[1].kind)
    }

    @Test
    fun `a running group is shown by name`() {
        val tunnel = TunnelState.Connected("wg", Instant.EPOCH, groupId = "auto")
        val state = widgetState(tunnel, listOf(wg, ovpn), listOf(group), AppSettings(defaultTarget = ConnectTarget.Single("ovpn")), ManagedPolicy())
        assertEquals(WidgetStatus.CONNECTED, state.status)
        assertEquals("Auto", state.name)
        assertEquals("group:auto", state.currentKey)
        assertTrue(state.active)
    }

    @Test
    fun `the policy hides the list, disallowed protocols and Disconnect`() {
        val policy = ManagedPolicy(allowProfileSwitch = false, allowUserDisconnect = false)
        val locked = widgetState(TunnelState.Disconnected, listOf(wg, ovpn), listOf(group), AppSettings(), policy)
        assertEquals(emptyList<WidgetItem>(), locked.items)
        assertEquals(false, locked.canSwitch)
        assertEquals(false, locked.canDisconnect)

        val wireGuardOnly = ManagedPolicy(allowedProtocols = setOf(Protocol.WIREGUARD))
        val state = widgetState(TunnelState.Disconnected, listOf(wg, ovpn), listOf(group), AppSettings(), wireGuardOnly)
        assertEquals(listOf("group:auto", "profile:wg"), state.items.map { it.key })
    }

    @Test
    fun `an error keeps its reason`() {
        val state = widgetState(TunnelState.Error("wg", "Handshake timed out"), listOf(wg), emptyList(), AppSettings(), ManagedPolicy())
        assertEquals(WidgetStatus.ERROR, state.status)
        assertEquals("Handshake timed out", state.error)
        assertEquals("Home WG", state.name)
    }

    private fun profile(id: String, name: String, protocol: Protocol) = Profile(
        id, name, protocol, ProfileSource.USER, locked = false, NetworkOptions(), ProtocolSettings.OpenVpn("client"), Instant.EPOCH,
    )
}
