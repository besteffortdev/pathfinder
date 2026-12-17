package com.pathfinder.vpn.feature.diagnostics

import java.security.Security
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CryptoChecksTest {
    @Test
    fun `JCA providers match the public vectors`() {
        val checks = CryptoChecks.run()
        assertEquals(3, checks.size)
        checks.forEach { assertEquals(CryptoChecks.Result.MATCH, it.result, it.algorithm) }
    }

    @Test
    fun `provider error and mismatched answer are distinct`() {
        val unavailable = CryptoChecks.check("test", "00") { error("unavailable") }
        val mismatch = CryptoChecks.check("test", "00") { Security.getProviders().first() to byteArrayOf(1) }
        assertEquals(CryptoChecks.Result.UNAVAILABLE, unavailable.result)
        assertEquals(CryptoChecks.Result.MISMATCH, mismatch.result)
    }
}
