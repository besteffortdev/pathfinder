package com.pathfinder.vpn.feature.failover

import com.pathfinder.vpn.core.model.HealthCheck
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HttpProbeTest {
    @Test
    fun `an unchanged address keeps the expected status, a new one expects 204`() {
        val old = HealthCheck.HttpProbe("https://a.example/health", expectStatus = 200)
        assertEquals(old, httpProbe(old, "https://a.example/health"))
        assertEquals(HealthCheck.HttpProbe("https://b.example"), httpProbe(old, "https://b.example"))
        assertEquals(204, httpProbe(HealthCheck.Handshake, "https://a.example/health").expectStatus)
    }
}
