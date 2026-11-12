package com.example.pathfinder_vpn.tunnel.openconnect

import org.infradead.libopenconnect.LibOpenConnect
import org.infradead.libopenconnect.LibOpenConnect.AuthForm

/**
 * Answers OpenConnect's login forms from the saved profile, without the user: the auth group
 * select gets [group], a text field the user name, a password field the password. Anything the
 * profile cannot answer (one-time codes, a second password, a second text prompt) stops the login
 * with [failure] set, as does a password the server asks for again (it was refused).
 */
internal class AuthFormFiller(
    private val username: String?,
    private val password: String?,
    private val group: String?,
) {
    var failure: String? = null
        private set

    private var groupChosen = false
    private val answered = mutableSetOf<String>()

    fun fill(form: AuthForm): Int {
        chooseGroup(form)?.let { return it }
        var usedText = false
        var usedPassword = false
        for (opt in form.opts) {
            if (opt === form.authgroupOpt || opt.flags and LibOpenConnect.OC_FORM_OPT_IGNORE.toLong() != 0L) continue
            when (opt.type) {
                LibOpenConnect.OC_FORM_OPT_TEXT -> {
                    if (usedText) return fail("The server asks for more than a user name (\"${opt.label()}\"); this is not supported yet")
                    opt.value = username ?: return fail("The server asks for a user name: add one to the profile")
                    usedText = true
                }
                LibOpenConnect.OC_FORM_OPT_PASSWORD -> {
                    if (usedPassword) return fail("The server asks for a second password or code (\"${opt.label()}\"); this is not supported yet")
                    if (!answered.add("password:" + opt.name)) return fail(refused(form))
                    opt.value = password ?: return fail("The server asks for a password: add one to the profile")
                    usedPassword = true
                }
                LibOpenConnect.OC_FORM_OPT_SELECT -> if (opt.value == null) opt.value = opt.choices.firstOrNull()?.name
                LibOpenConnect.OC_FORM_OPT_TOKEN -> return fail("The server asks for a one-time code; this is not supported yet")
                else -> Unit // hidden fields are sent as they are
            }
        }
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
}
