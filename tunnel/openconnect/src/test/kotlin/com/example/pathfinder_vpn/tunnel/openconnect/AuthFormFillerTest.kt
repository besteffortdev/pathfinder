package com.example.pathfinder_vpn.tunnel.openconnect

import org.infradead.libopenconnect.LibOpenConnect
import org.infradead.libopenconnect.LibOpenConnect.AuthForm
import org.infradead.libopenconnect.LibOpenConnect.FormChoice
import org.infradead.libopenconnect.LibOpenConnect.FormOpt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AuthFormFillerTest {
    private fun opt(type: Int, name: String, vararg choices: String) = FormOpt().apply {
        this.type = type
        this.name = name
        label = "$name:"
        choices.forEach { c -> this.choices.add(FormChoice().apply { this.name = c; label = c.uppercase() }) }
    }

    private fun form(vararg opts: FormOpt, group: FormOpt? = null) = AuthForm().apply {
        group?.let { this.opts.add(it); authgroupOpt = it }
        this.opts.addAll(opts)
    }

    private val user get() = opt(LibOpenConnect.OC_FORM_OPT_TEXT, "username")
    private val pass get() = opt(LibOpenConnect.OC_FORM_OPT_PASSWORD, "password")

    @Test
    fun `fills user name and password`() {
        val filler = AuthFormFiller("alice", "pw", null)
        val f = form(user, pass)
        assertEquals(LibOpenConnect.OC_FORM_RESULT_OK, filler.fill(f))
        assertEquals("alice", f.opts[0].value)
        assertEquals("pw", f.opts[1].value)
        assertNull(filler.failure)
    }

    @Test
    fun `selects the group once, by name or label`() {
        val filler = AuthFormFiller("alice", "pw", "staff")
        val group = opt(LibOpenConnect.OC_FORM_OPT_SELECT, "group_list", "default", "staff").apply { value = "default" }
        val f = form(user, pass, group = group)
        assertEquals(LibOpenConnect.OC_FORM_RESULT_NEWGROUP, filler.fill(f))
        assertEquals("staff", group.value)
        // The server sends the staff form: filled normally.
        assertEquals(LibOpenConnect.OC_FORM_RESULT_OK, filler.fill(f))
        assertEquals("alice", f.opts[1].value)

        val byLabel = opt(LibOpenConnect.OC_FORM_OPT_SELECT, "g", "staff").apply { value = "x" }
        assertEquals(LibOpenConnect.OC_FORM_RESULT_NEWGROUP, AuthFormFiller(null, null, "STAFF").fill(form(group = byLabel)))
    }

    @Test
    fun `unknown group fails with the offered ones`() {
        val filler = AuthFormFiller("alice", "pw", "nope")
        val group = opt(LibOpenConnect.OC_FORM_OPT_SELECT, "group_list", "default")
        assertEquals(LibOpenConnect.OC_FORM_RESULT_CANCELLED, filler.fill(form(user, group = group)))
        assertTrue(filler.failure!!.contains("DEFAULT"))
    }

    @Test
    fun `password asked again means it was refused`() {
        val filler = AuthFormFiller("alice", "wrong", null)
        assertEquals(LibOpenConnect.OC_FORM_RESULT_OK, filler.fill(form(user, pass)))
        val again = form(user, pass).apply { error = "Login failed." }
        assertEquals(LibOpenConnect.OC_FORM_RESULT_CANCELLED, filler.fill(again))
        assertEquals("Sign-in refused: Login failed.", filler.failure)
    }

    @Test
    fun `prompts the profile cannot answer stop the login`() {
        val token = opt(LibOpenConnect.OC_FORM_OPT_TOKEN, "otp")
        assertEquals(LibOpenConnect.OC_FORM_RESULT_CANCELLED, AuthFormFiller("a", "p", null).fill(form(user, pass, token)))

        val second = opt(LibOpenConnect.OC_FORM_OPT_PASSWORD, "secondary_password")
        val filler = AuthFormFiller("a", "p", null)
        assertEquals(LibOpenConnect.OC_FORM_RESULT_CANCELLED, filler.fill(form(user, pass, second)))
        assertTrue(filler.failure!!.contains("secondary_password"))

        val noPassword = AuthFormFiller("a", null, null)
        assertEquals(LibOpenConnect.OC_FORM_RESULT_CANCELLED, noPassword.fill(form(user, pass)))
        assertTrue(noPassword.failure!!.contains("password"))
    }

    @Test
    fun `hidden and ignored fields are left alone, selects default to the first choice`() {
        val hidden = opt(LibOpenConnect.OC_FORM_OPT_HIDDEN, "csrf").apply { value = "t" }
        val ignored = opt(LibOpenConnect.OC_FORM_OPT_TEXT, "extra").apply { flags = LibOpenConnect.OC_FORM_OPT_IGNORE.toLong() }
        val realm = opt(LibOpenConnect.OC_FORM_OPT_SELECT, "realm", "users", "admins")
        val f = form(user, pass, hidden, ignored, realm)
        assertEquals(LibOpenConnect.OC_FORM_RESULT_OK, AuthFormFiller("a", "p", null).fill(f))
        assertEquals("t", hidden.value)
        assertNull(ignored.value)
        assertEquals("users", realm.value)
    }
}
