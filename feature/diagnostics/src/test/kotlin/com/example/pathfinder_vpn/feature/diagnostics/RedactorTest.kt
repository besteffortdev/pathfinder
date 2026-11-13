package com.example.pathfinder_vpn.feature.diagnostics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class RedactorTest {
    private val redactor = Redactor(listOf("hunter2-long", "alice@corp", "123"))

    @Test
    fun `stored secrets are removed by value, but not very short ones`() {
        assertEquals("login [secret] with [secret], code 123", redactor.redact("login alice@corp with hunter2-long, code 123"))
    }

    @Test
    fun `secret-shaped values are removed`() {
        val text = """
            PrivateKey = yAnz5TF+lXXJte14tji3zlMNq+hd2rYUIgJBgB3fBmk=
            auth password=abc123; token: "x y z" Set-Cookie: webvpn=ABCDEF
            https://bob:pw@vpn.example.com/login
            -----BEGIN PRIVATE KEY-----
            MIIEvQ
            -----END PRIVATE KEY-----
        """.trimIndent()
        val out = redactor.redact(text)
        listOf("yAnz5TF", "abc123", "x y z", "ABCDEF", "bob", "pw@", "MIIEvQ").forEach {
            assertFalse(out.contains(it), "$it left in:\n$out")
        }
        assertEquals(true, out.contains("https://[secret]@vpn.example.com/login"))
        assertEquals(true, out.contains("-----BEGIN PRIVATE KEY----- [removed] -----END PRIVATE KEY-----"))
    }

    @Test
    fun `ordinary log lines are kept`() {
        val line = "11-13 10:00:01.123  4567  4590 I charon  : 09[IKE] establishing CHILD_SA home{1}, health check passed (2 of 2)"
        assertEquals(line, redactor.redact(line))
    }
}
