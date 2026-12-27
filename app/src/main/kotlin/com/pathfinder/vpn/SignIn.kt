package com.pathfinder.vpn

import com.pathfinder.vpn.core.designsystem.appString
import androidx.compose.ui.res.stringResource
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pathfinder.vpn.config.managed.ManagedPolicyRepository
import com.pathfinder.vpn.core.datastore.SettingsRepository
import com.pathfinder.vpn.core.designsystem.PathfinderTheme
import com.pathfinder.vpn.core.designsystem.PathfinderTopBar
import com.pathfinder.vpn.core.model.AppSettings
import com.pathfinder.vpn.core.model.ThemeMode
import com.pathfinder.vpn.tunnel.api.SignInPrompts
import com.pathfinder.vpn.tunnel.api.SignInRequest
import com.pathfinder.vpn.tunnel.api.WebPage
import com.pathfinder.vpn.tunnel.orchestrator.ConnectionManager
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope
import com.pathfinder.vpn.core.designsystem.closeBrowserPages
import com.pathfinder.vpn.core.designsystem.openBrowserPage
import org.json.JSONArray

/**
 * What an engine needs from the user while signing in (SignInPrompts): a code or password form,
 * a web sign-in (SAML/SSO) in a WebView, or a note while the user's browser does it. Closes when
 * the engine has its answer.
 */
@AndroidEntryPoint
class SignInActivity : ComponentActivity() {
    @Inject lateinit var prompts: SignInPrompts
    @Inject lateinit var connection: ConnectionManager
    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var policyRepository: ManagedPolicyRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Passwords and codes: no screenshots, nothing in the recent apps view.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        // A browser sign-in that ends (NetBird's last page never redirects): close its Custom Tab
        // now, while this activity is still behind it; the content then finishes as usual.
        lifecycleScope.launch {
            var inBrowser = false
            prompts.pending.collect { pending ->
                if ((pending?.request as? SignInRequest.Web)?.external == true) {
                    inBrowser = true
                } else if (inBrowser) {
                    inBrowser = false
                    closeBrowserPages()
                }
            }
        }
        setContent {
            val settings by settingsRepository.settings.collectAsStateWithLifecycle(initialValue = AppSettings())
            val policy by policyRepository.policy.collectAsStateWithLifecycle()
            val dark = when (policy.theme ?: settings.theme) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            val pending by prompts.pending.collectAsStateWithLifecycle()
            PathfinderTheme(darkTheme = dark) {
                val current = pending
                LaunchedEffect(current == null) { if (current == null) finish() }
                if (current != null) {
                    when (val request = current.request) {
                        is SignInRequest.Form -> FormScreen(request, onAnswer = { prompts.answer(current, it) })
                        is SignInRequest.Web -> if (request.external) {
                            ExternalScreen(request, onStop = { connection.disconnect(); finish() })
                        } else {
                            WebScreen(request, onCancel = { prompts.answer(current, null) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FormScreen(form: SignInRequest.Form, onAnswer: (Map<String, String>?) -> Unit) {
    val values = remember(form) { mutableStateMapOf<String, String>() }
    BackHandler { onAnswer(null) }
    Scaffold(topBar = { PathfinderTopBar(title = { Text(stringResource(R.string.main_sign_in_to, form.profileName)) }) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            form.message?.let { Text(it) }
            form.fields.forEach { field ->
                OutlinedTextField(
                    value = values[field.name].orEmpty(),
                    onValueChange = { values[field.name] = it },
                    label = { Text(field.label.ifEmpty { field.name }) },
                    singleLine = true,
                    visualTransformation = if (field.kind == SignInRequest.Form.Kind.PASSWORD) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        keyboardType = when (field.kind) {
                            SignInRequest.Form.Kind.PASSWORD -> KeyboardType.Password
                            SignInRequest.Form.Kind.CODE -> KeyboardType.Ascii
                            else -> KeyboardType.Text
                        },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onAnswer(form.fields.associate { it.name to values[it.name].orEmpty() }) }) { Text(stringResource(R.string.main_sign_in_2)) }
                TextButton(onClick = { onAnswer(null) }) { Text(stringResource(R.string.main_cancel)) }
            }
        }
    }
}

/** The identity provider's pages; every loaded page goes to the engine, which says when it is done. */
@SuppressLint("SetJavaScriptEnabled") // identity providers need it
@Composable
private fun WebScreen(web: SignInRequest.Web, onCancel: () -> Unit) {
    BackHandler { onCancel() }
    Scaffold(
        topBar = {
            PathfinderTopBar(
                title = { Text(stringResource(R.string.main_sign_in_to, web.profileName)) },
                navigationIcon = { TextButton(onClick = onCancel) { Text(stringResource(R.string.main_cancel)) } },
            )
        },
    ) { padding ->
        AndroidView(
            modifier = Modifier.fillMaxSize().padding(padding),
            factory = { context ->
                WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            val cookies = cookiePairs(CookieManager.getInstance().getCookie(url))
                            // GlobalProtect puts the SAML result in the page as well as in headers WebView can't see.
                            view.evaluateJavascript("document.documentElement.outerHTML") { html ->
                                val text = runCatching { JSONArray("[$html]").getString(0) }.getOrDefault("")
                                web.pageLoaded(WebPage(url, cookies, globalProtectFields(text)))
                            }
                        }
                    }
                    loadUrl(web.url)
                }
            },
            onRelease = { it.destroy() },
        )
    }
}

@Composable
private fun ExternalScreen(web: SignInRequest.Web, onStop: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // A Custom Tab in this activity's task, closed again when the sign-in ends (see onCreate).
    LaunchedEffect(web) { context.openBrowserPage(web.url) }
    Scaffold(topBar = { PathfinderTopBar(title = { Text(stringResource(R.string.main_sign_in_to, web.profileName)) }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.main_continue_in_your_browser_the_vpn))
            TextButton(onClick = { context.openBrowserPage(web.url) }) { Text(stringResource(R.string.main_open_the_browser_again)) }
            TextButton(onClick = onStop) { Text(stringResource(R.string.main_stop_connecting)) }
        }
    }
}

/** "a=1; b=2" as name, value pairs. */
internal fun cookiePairs(header: String?): List<Pair<String, String>> =
    header.orEmpty().split(';').mapNotNull { part ->
        val name = part.substringBefore('=').trim()
        if (name.isEmpty()) null else name to part.substringAfter('=', "").trim()
    }

/** The <saml-username>, <prelogin-cookie>... values a GlobalProtect portal writes into its final page. */
internal fun globalProtectFields(html: String): List<Pair<String, String>> =
    listOf("saml-auth-status", "saml-username", "prelogin-cookie", "portal-userauthcookie").mapNotNull { tag ->
        Regex("<$tag>([^<]*)</$tag>").find(html)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { tag to it }
    }

/** Brings up the sign-in screen: directly when the app is in front, otherwise through a notification. */
@Singleton
class SignInNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prompts: SignInPrompts,
    private val discretion: Discretion,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun start() {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, appString(R.string.main_sign_in), NotificationManager.IMPORTANCE_HIGH))
        scope.launch {
            prompts.pending.collect { pending ->
                if (pending == null) {
                    manager.cancel(NOTIFICATION_ID)
                    return@collect
                }
                val open = Intent(context, SignInActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                val discreet = discretion.active()
                val notification = Notification.Builder(context, CHANNEL_ID)
                    .setSmallIcon(notificationIcon(discreet))
                    .setContentTitle(appString(if (discreet) R.string.main_action_needed else R.string.main_sign_in_needed))
                    .setContentText(if (discreet) appString(R.string.main_tap_to_open) else appString(R.string.main_tap_to_continue, pending.request.profileName))
                    .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                    .setCategory(Notification.CATEGORY_STATUS)
                    .setOngoing(true)
                    .build()
                runCatching { manager.notify(NOTIFICATION_ID, notification) }
                // Works while the app is in front (the usual case: the user tapped Connect); Android
                // ignores it from the background, where the notification remains.
                runCatching { context.startActivity(open) }
            }
        }
    }

    private companion object {
        const val CHANNEL_ID = "sign_in"
        const val NOTIFICATION_ID = 9 // 1, 7 and 8 are taken
    }
}
