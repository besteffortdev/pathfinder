package com.pathfinder.vpn.tunnel.openconnect

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ReportsLossTest {
    @Test
    fun `a lost session is told from a lost UDP channel and other messages`() {
        val lost = listOf(
            "sleep 10s, remaining timeout 300s",
            "CSTP Dead Peer Detection detected dead peer!",
            "GPST Dead Peer Detection detected dead peer!",
            "TCP Dead Peer Detection detected dead peer!",
        )
        val fine = listOf("DTLS Dead Peer Detection detected dead peer!", "ESP detected dead peer", "CSTP rekey due", "Connected as 10.0.0.2")
        assertEquals(lost, (lost + fine).filter(SslVpnEngine::reportsLoss))
    }
}
