package com.pathfinder.vpn.core.model

import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class KnoxVpnStateTest {
    private fun state(state: TunnelState, exists: Boolean = true, session: String? = "a") = knoxVpnState(state, "a", exists, session)

    @Test
    fun `codes match the AIDL`() {
        assertEquals(listOf(1, 2, 3, 4, 5, 6), KnoxVpnState.entries.map { it.code })
    }

    @Test
    fun `states of this profile map to Knox states`() {
        assertEquals(KnoxVpnState.CONNECTED, state(TunnelState.Connected("a", Instant.EPOCH, null)))
        assertEquals(KnoxVpnState.CONNECTING, state(TunnelState.Connecting("a", 1, null)))
        assertEquals(KnoxVpnState.CONNECTING, state(TunnelState.FailingOver("b", "a", "lost")))
        assertEquals(KnoxVpnState.CONNECTING, state(TunnelState.Blocking("retrying")))
        assertEquals(KnoxVpnState.FAILED, state(TunnelState.Error("a", "refused")))
        assertEquals(KnoxVpnState.FAILED, state(TunnelState.Error(null, "no consent")))
        assertEquals(KnoxVpnState.IDLE, state(TunnelState.Disconnected))
        assertEquals(KnoxVpnState.DELETED, state(TunnelState.Connected("a", Instant.EPOCH, null), exists = false))
    }

    @Test
    fun `another profile's session leaves this one idle`() {
        assertEquals(KnoxVpnState.IDLE, state(TunnelState.Connected("b", Instant.EPOCH, null), session = "b"))
        assertEquals(KnoxVpnState.IDLE, state(TunnelState.FailingOver("a", "b", "lost"), session = "b"))
        assertEquals(KnoxVpnState.IDLE, state(TunnelState.Blocking("retrying"), session = "b"))
        assertEquals(KnoxVpnState.IDLE, state(TunnelState.Error(null, "no consent"), session = null))
        assertEquals(KnoxVpnState.IDLE, state(TunnelState.Error("b", "refused"), session = "b"))
    }
}
