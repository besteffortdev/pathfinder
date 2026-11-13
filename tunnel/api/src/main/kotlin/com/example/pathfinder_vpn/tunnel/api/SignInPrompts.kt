package com.example.pathfinder_vpn.tunnel.api

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Something only the user can answer while an engine signs in. */
sealed interface SignInRequest {
    val profileName: String

    /** A login form the profile can't fill: a one-time code, a second password, a missing user name. */
    data class Form(
        override val profileName: String,
        /** The server's own text, if any (banner or message). */
        val message: String?,
        val fields: List<Field>,
    ) : SignInRequest {
        data class Field(val name: String, val label: String, val kind: Kind, val choices: List<Choice> = emptyList())

        enum class Kind { TEXT, PASSWORD, CODE, CHOICE }

        data class Choice(val name: String, val label: String)
    }

    /**
     * A web sign-in (SAML/SSO). In the app's browser ([external] false) each loaded page goes to
     * the engine through [pageLoaded] until it has its token; [external] pages open in the
     * user's browser, which hands the token back to the engine by itself.
     */
    class Web(override val profileName: String, val url: String, val external: Boolean) : SignInRequest {
        private val _pages = Channel<WebPage>(Channel.UNLIMITED)
        val pages: ReceiveChannel<WebPage> get() = _pages

        fun pageLoaded(page: WebPage) {
            _pages.trySend(page)
        }

        /** The user closed the page. */
        fun cancel() {
            _pages.close()
        }
    }
}

/** One loaded page of a web sign-in: its address, its cookies and what it says (name, value). */
data class WebPage(val url: String, val cookies: List<Pair<String, String>>, val headers: List<Pair<String, String>>)

/**
 * Engines ask, the UI answers (the sign-in screen, through a notification when the app is not in
 * front). One request at a time; [pending] is what the screen shows.
 */
@Singleton
class SignInPrompts @Inject constructor() {
    class Pending internal constructor(val request: SignInRequest) {
        internal val answer = CompletableDeferred<Map<String, String>?>()
    }

    private val _pending = MutableStateFlow<Pending?>(null)
    val pending: StateFlow<Pending?> = _pending.asStateFlow()

    /** Shows [form] and waits for the values by field name; null when the user cancels. */
    suspend fun ask(form: SignInRequest.Form): Map<String, String>? {
        val pending = Pending(form)
        _pending.value = pending
        try {
            return pending.answer.await()
        } finally {
            _pending.compareAndSet(pending, null)
        }
    }

    /** From the screen: the values, or null to cancel. */
    fun answer(pending: Pending, values: Map<String, String>?) {
        if (pending.request is SignInRequest.Web && values == null) pending.request.cancel()
        pending.answer.complete(values)
    }

    /** Shows [web] while [block] runs: it reads the pages, and the screen closes when it returns. */
    suspend fun <T> show(web: SignInRequest.Web, block: suspend () -> T): T {
        val pending = Pending(web)
        _pending.value = pending
        try {
            return block()
        } finally {
            _pending.compareAndSet(pending, null)
        }
    }
}
