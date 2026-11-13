package com.example.pathfinder_vpn.tunnel.openconnect

import com.example.pathfinder_vpn.tunnel.api.SignInRequest
import com.example.pathfinder_vpn.tunnel.api.SignInRequest.Form.Field
import com.example.pathfinder_vpn.tunnel.api.SignInRequest.Form.Kind
import org.infradead.libopenconnect.LibOpenConnect
import org.infradead.libopenconnect.LibOpenConnect.AuthForm

/**
 * Answers OpenConnect's login forms: the auth group select gets [group], the first text field the
 * user name, the first password field the password. What the profile can't answer (a one-time
 * code, a second password, a missing user name or password) goes to the user through [ask], which
 * blocks until they answer and returns null when they cancel. A password the server asks for again
 * was refused: that stops the login with [failure] set rather than lock the account.
 */
internal class AuthFormFiller(
    private val profileName: String,
    private val username: String?,
    private val password: String?,
    private val group: String?,
    private val ask: (SignInRequest.Form) -> Map<String, String>?,
) {
    var failure: String? = null
        private set

    private var groupChosen = false
    /** The field the saved password went into; a field with another name later is a second factor. */
    private var passwordField: String? = null
    private val answered = mutableSetOf<String>()

    fun fill(form: AuthForm): Int {
        chooseGroup(form)?.let { return it }
        // OpenConnect asks for a client certificate's passphrase with a form of its own.
        if (form.authID?.startsWith("openconnect_") == true) return fail("The client certificate's password is wrong")
        val questions = mutableListOf<Pair<LibOpenConnect.FormOpt, Field>>()
        var usedText = false
        var usedPassword = false
        for (opt in form.opts) {
            if (opt === form.authgroupOpt || opt.flags and LibOpenConnect.OC_FORM_OPT_IGNORE.toLong() != 0L) continue
            val label = opt.label()
            when (opt.type) {
                LibOpenConnect.OC_FORM_OPT_TEXT -> {
                    if (!usedText && username != null) opt.value = username else questions += opt to Field(opt.name, label, Kind.TEXT)
                    usedText = true
                }
                LibOpenConnect.OC_FORM_OPT_PASSWORD -> when {
                    CODE.containsMatchIn(label) || CODE.containsMatchIn(opt.name.orEmpty()) -> questions += opt to Field(opt.name, label, Kind.CODE)
                    usedPassword || (passwordField != null && opt.name != passwordField) ->
                        questions += opt to Field(opt.name, label, Kind.PASSWORD)
                    password == null -> {
                        questions += opt to Field(opt.name, label, Kind.PASSWORD)
                        usedPassword = true
                    }
                    !answered.add(opt.name.orEmpty()) -> return fail(refused(form))
                    else -> {
                        opt.value = password
                        passwordField = opt.name
                        usedPassword = true
                    }
                }
                // Other selects (a realm, a region) keep their first choice, as before.
                LibOpenConnect.OC_FORM_OPT_SELECT -> if (opt.value == null) opt.value = opt.choices.firstOrNull()?.name
                LibOpenConnect.OC_FORM_OPT_TOKEN -> questions += opt to Field(opt.name, label, Kind.CODE)
                else -> Unit // hidden fields are sent as they are; SSO fields are filled after the web sign-in
            }
        }
        if (questions.isEmpty()) return LibOpenConnect.OC_FORM_RESULT_OK
        val message = listOfNotNull(form.banner, form.message, form.error).map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("\n")
        val answers = ask(SignInRequest.Form(profileName, message.ifEmpty { null }, questions.map { it.second }))
            ?: return fail("Sign-in cancelled")
        questions.forEach { (opt, field) -> opt.value = answers[field.name].orEmpty() }
        return LibOpenConnect.OC_FORM_RESULT_OK
    }

    /** Selects the profile's group once; the server then sends that group's form. */
    private fun chooseGroup(form: AuthForm): Int? {
        val opt = form.authgroupOpt ?: return null
        val wanted = group?.takeIf { it.isNotBlank() } ?: return null
        if (groupChosen) return null
        groupChosen = true
        val choice = opt.choices.firstOrNull { it.name.equals(wanted, true) || it.label.equals(wanted, true) }
            ?: return fail("The server has no group \"$wanted\" (it offers: ${opt.choices.joinToString { it.label ?: it.name }})")
        if (choice.name == opt.value) return null
        opt.value = choice.name
        return LibOpenConnect.OC_FORM_RESULT_NEWGROUP
    }

    private fun refused(form: AuthForm): String {
        val reason = form.error ?: form.message
        return "Sign-in refused" + if (reason.isNullOrBlank()) ": check the user name and password" else ": ${reason.trim()}"
    }

    private fun fail(reason: String): Int {
        failure = reason
        return LibOpenConnect.OC_FORM_RESULT_CANCELLED
    }

    private fun LibOpenConnect.FormOpt.label() = (label ?: name ?: "").trim().trimEnd(':')

    private companion object {
        /** Labels of one-time codes and other second factors, e.g. "Token Code", "Verification code", "Passcode". */
        val CODE = Regex("(?i)code|token|otp|one[- ]time|verification|2fa|mfa|challenge|\\bpin\\b|secondary|second password|answer|response")
    }
}
