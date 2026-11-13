package com.example.pathfinder_vpn.tunnel.openconnect

import com.example.pathfinder_vpn.tunnel.api.SignInRequest
import com.example.pathfinder_vpn.tunnel.api.SignInRequest.Form.Kind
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

    // What the user was asked, and their answers by field name (null: they cancel).
    private val asked = mutableListOf<SignInRequest.Form>()
    private var answers: Map<String, String>? = null

    private fun filler(username: String?, password: String?, group: String?) =
        AuthFormFiller("Office", username, password, group) { asked += it; answers }

    @Test
    fun `fills user name and password`() {
        val filler = filler("alice", "pw", null)
        val f = form(user, pass)
        assertEquals(LibOpenConnect.OC_FORM_RESULT_OK, filler.fill(f))
        assertEquals("alice", f.opts[0].value)
        assertEquals("pw", f.opts[1].value)
        assertNull(filler.failure)
    }

    @Test
    fun `selects the group once, by name or label`() {
        val filler = filler("alice", "pw", "staff")
        val group = opt(LibOpenConnect.OC_FORM_OPT_SELECT, "group_list", "default", "staff").apply { value = "default" }
        val f = form(user, pass, group = group)
        assertEquals(LibOpenConnect.OC_FORM_RESULT_NEWGROUP, filler.fill(f))
        assertEquals("staff", group.value)
        // The server sends the staff form: filled normally.
        assertEquals(LibOpenConnect.OC_FORM_RESULT_OK, filler.fill(f))
        assertEquals("alice", f.opts[1].value)

        val byLabel = opt(LibOpenConnect.OC_FORM_OPT_SELECT, "g", "staff").apply { value = "x" }
        assertEquals(LibOpenConnect.OC_FORM_RESULT_NEWGROUP, filler(null, null, "STAFF").fill(form(group = byLabel)))
    }

    @Test
    fun `unknown group fails with the offered ones`() {
        val filler = filler("alice", "pw", "nope")
        val group = opt(LibOpenConnect.OC_FORM_OPT_SELECT, "group_list", "default")
        assertEquals(LibOpenConnect.OC_FORM_RESULT_CANCELLED, filler.fill(form(user, group = group)))
        assertTrue(filler.failure!!.contains("DEFAULT"))
    }

    @Test
    fun `password asked again means it was refused`() {
        val filler = filler("alice", "wrong", null)
        assertEquals(LibOpenConnect.OC_FORM_RESULT_OK, filler.fill(form(user, pass)))
        val again = form(user, pass).apply { error = "Login failed." }
        assertEquals(LibOpenConnect.OC_FORM_RESULT_CANCELLED, filler.fill(again))
        assertEquals("Sign-in refused: Login failed.", filler.failure)
    }

    @Test
    fun `hidden and ignored fields are left alone, selects default to the first choice`() {
        val hidden = opt(LibOpenConnect.OC_FORM_OPT_HIDDEN, "csrf").apply { value = "t" }
        val ignored = opt(LibOpenConnect.OC_FORM_OPT_TEXT, "extra").apply { flags = LibOpenConnect.OC_FORM_OPT_IGNORE.toLong() }
        val realm = opt(LibOpenConnect.OC_FORM_OPT_SELECT, "realm", "users", "admins")
        val f = form(user, pass, hidden, ignored, realm)
        assertEquals(LibOpenConnect.OC_FORM_RESULT_OK, filler("a", "p", null).fill(f))
        assertEquals("t", hidden.value)
        assertNull(ignored.value)
        assertEquals("users", realm.value)
    }

    @Test
    fun `a one-time code or a second password is asked, then sent`() {
        answers = mapOf("secondary_password" to "123456")
        val second = opt(LibOpenConnect.OC_FORM_OPT_PASSWORD, "secondary_password")
        val f = form(user, pass, second).apply { message = "Enter your code" }
        assertEquals(LibOpenConnect.OC_FORM_RESULT_OK, filler("a", "p", null).fill(f))
        assertEquals("p", pass.let { f.opts[1].value })
        assertEquals("123456", second.value)
        val question = asked.single()
        assertEquals("Office", question.profileName)
        assertEquals("Enter your code", question.message)
        assertEquals(listOf(Kind.CODE), question.fields.map { it.kind })
    }

    @Test
    fun `a challenge form after the login asks the user instead of resending the password`() {
        val filler = filler("a", "p", null)
        assertEquals(LibOpenConnect.OC_FORM_RESULT_OK, filler.fill(form(user, pass)))
        answers = mapOf("answer" to "42")
        val challenge = opt(LibOpenConnect.OC_FORM_OPT_PASSWORD, "answer").apply { label = "Response:" }
        assertEquals(LibOpenConnect.OC_FORM_RESULT_OK, filler.fill(form(challenge)))
        assertEquals("42", challenge.value)

        // A token field (FortiToken, RSA) is a code too.
        answers = mapOf("otp" to "999")
        val token = opt(LibOpenConnect.OC_FORM_OPT_TOKEN, "otp")
        assertEquals(LibOpenConnect.OC_FORM_RESULT_OK, filler.fill(form(token)))
        assertEquals("999", token.value)
    }

    @Test
    fun `a missing user name or password is asked, and cancelling stops the login`() {
        answers = mapOf("username" to "bob", "password" to "typed")
        val f = form(user, pass)
        assertEquals(LibOpenConnect.OC_FORM_RESULT_OK, filler(null, null, null).fill(f))
        assertEquals(listOf("bob", "typed"), f.opts.map { it.value })
        assertEquals(listOf(Kind.TEXT, Kind.PASSWORD), asked.single().fields.map { it.kind })

        answers = null
        val cancelled = filler("a", null, null)
        assertEquals(LibOpenConnect.OC_FORM_RESULT_CANCELLED, cancelled.fill(form(user, pass)))
        assertEquals("Sign-in cancelled", cancelled.failure)
    }

    @Test
    fun `a wrong certificate password is not answered with the account password`() {
        val f = form(opt(LibOpenConnect.OC_FORM_OPT_PASSWORD, "openconnect_pkcs12")).apply { authID = "openconnect_pkcs12" }
        val filler = filler("a", "p", null)
        assertEquals(LibOpenConnect.OC_FORM_RESULT_CANCELLED, filler.fill(f))
        assertEquals("The client certificate's password is wrong", filler.failure)
    }
}
