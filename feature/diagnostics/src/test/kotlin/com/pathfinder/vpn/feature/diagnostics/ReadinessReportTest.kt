package com.pathfinder.vpn.feature.diagnostics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReadinessReportTest {
    @Test
    fun `the local hardware reference requires all three characteristics`() {
        assertTrue(samsungKernelCandidate("SM-S911W", "SM8550", "5.15.197-android13"))
        assertFalse(samsungKernelCandidate("SM-S911W", "SM8550", "6.1.0"))
        assertFalse(samsungKernelCandidate("SM-S911W", "other", "5.15.197"))
        assertFalse(samsungKernelCandidate("SM-S918W", "SM8550", "5.15.197"))
    }

    @Test
    fun `export retains the scope and all evidence limitations`() {
        val report = ReadinessReport(
            "FIPS readiness", "Validation unconfirmed",
            listOf(ReportSection("Algorithms", listOf("SHA-256" to "Match"), "JCA only")),
        )
        assertEquals("FIPS readiness\nValidation unconfirmed\n\nAlgorithms\nSHA-256 — Match\nJCA only\n", report.export())
    }
}
