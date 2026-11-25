package com.pathfinder.vpn.feature.wizard

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.pathfinder.vpn.core.designsystem.PathfinderIcons
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Proton's sign-in on the wizard's provider step. */
data class ProtonForm(
    val username: String = "",
    val password: String = "",
    val code: String = "",
    val phase: Phase = Phase.SIGN_IN,
    val busy: Boolean = false,
    /** Proton wants this CAPTCHA page solved before it signs in. */
    val captchaUrl: String? = null,
    val netShield: Proton.NetShield = Proton.NetShield.OFF,
    /** Proton's own words for the last failed sign-in, shown in a card that swipes away. */
    val failure: String? = null,
) {
    enum class Phase { SIGN_IN, CODE, SIGNED_IN }
}

/**
 * A provider's account, then countries ▸ cities ▸ servers to tick; each ticked server becomes a
 * profile. Hundreds of servers: a lazy list, so not inside the wizard's scrolling column.
 */
@Composable
internal fun ServerImportStep(state: WizardUiState, viewModel: WizardViewModel, modifier: Modifier = Modifier) {
    val picker = state.servers
    val proton = state.proton
    val showServers = state.provider == ServerProvider.MULLVAD || proton.phase == ProtonForm.Phase.SIGNED_IN
    val rows = remember(picker.countries, picker.query, picker.selected, picker.expanded) { picker.rows() }
    val searching = picker.query.isNotBlank()
    val onChange = viewModel::updateServers
    Column(modifier.fillMaxSize().imePadding()) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item(key = "account") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    when (state.provider) {
                        ServerProvider.MULLVAD -> MullvadAccount(state.mullvadAccount, viewModel::setMullvadAccount)
                        ServerProvider.PROTON -> ProtonAccount(proton, viewModel)
                    }
                }
            }
            if (showServers) when {
                picker.loading -> item(key = "loading") {
                    Row(
                        modifier = Modifier.padding(vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(24.dp))
                        Text(stringResource(R.string.wizard_servers_loading))
                    }
                }
                picker.loadError != null -> item(key = "failed") {
                    Column(Modifier.padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(picker.loadError, color = MaterialTheme.colorScheme.error)
                        OutlinedButton(onClick = viewModel::loadServers) { Text(stringResource(R.string.wizard_mullvad_retry)) }
                    }
                }
                else -> {
                    item(key = "search") {
                        OutlinedTextField(
                            value = picker.query,
                            onValueChange = { v -> onChange { it.copy(query = v) } },
                            label = { Text(stringResource(R.string.wizard_mullvad_search)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp),
                        )
                    }
                    if (rows.isEmpty()) item(key = "none") { Text(stringResource(R.string.wizard_mullvad_no_match)) }
                    items(rows, key = { row ->
                        when (row) {
                            is ServerPicker.Row.Country -> "c:${row.key}"
                            is ServerPicker.Row.City -> "t:${row.key}"
                            is ServerPicker.Row.Relay -> "r:${row.key}"
                        }
                    }) { row ->
                        when (row) {
                            is ServerPicker.Row.Country -> GroupRow(
                                level = 0,
                                label = row.country.name,
                                chosen = row.chosen,
                                total = row.country.relays.size,
                                selection = row.selection,
                                expanded = row.expanded,
                                onToggle = { onChange { it.toggle(row.country.relays) } },
                                onExpand = if (searching) null else ({ onChange { it.toggleExpanded(row.key) } }),
                            )
                            is ServerPicker.Row.City -> GroupRow(
                                level = 1,
                                label = row.city.name,
                                chosen = row.chosen,
                                total = row.city.relays.size,
                                selection = row.selection,
                                expanded = row.expanded,
                                onToggle = { onChange { it.toggle(row.city.relays) } },
                                onExpand = if (searching) null else ({ onChange { it.toggleExpanded(row.key) } }),
                            )
                            is ServerPicker.Row.Relay -> Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .toggleable(row.selected, role = Role.Checkbox) { onChange { it.toggle(listOf(row.relay)) } }
                                    .padding(start = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = row.selected, onCheckedChange = null, modifier = Modifier.padding(12.dp))
                                Column {
                                    Text(row.relay.name, style = MaterialTheme.typography.bodyMedium)
                                    row.relay.detail?.let {
                                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (showServers) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    onClick = { onChange { it.copy(selected = emptySet()) } },
                    enabled = picker.selected.isNotEmpty() && !picker.importing,
                ) { Text(stringResource(R.string.wizard_mullvad_clear)) }
                Button(
                    onClick = viewModel::importServers,
                    enabled = picker.selected.isNotEmpty() && !picker.importing,
                    modifier = Modifier.weight(1f),
                ) {
                    if (picker.importing) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Text(stringResource(R.string.wizard_mullvad_import, picker.selected.size))
                    }
                }
            }
        }
    }
    proton.captchaUrl?.takeIf { state.provider == ServerProvider.PROTON }?.let { url ->
        CaptchaDialog(url, viewModel::protonCaptchaSolved)
    }
    proton.failure?.takeIf { state.provider == ServerProvider.PROTON }?.let { failure ->
        Box(modifier.fillMaxSize().imePadding().padding(16.dp), contentAlignment = Alignment.BottomCenter) {
            // A new failure gets a fresh card, not the swiped-away one.
            key(failure) { FailureCard(failure) { viewModel.updateProton { it.copy(failure = null) } } }
        }
    }
}

/** The error in Proton's words; swiped away either side (or tapped, for accessibility). */
@Composable
private fun FailureCard(text: String, onDismiss: () -> Unit) {
    val swipe = rememberSwipeToDismissBoxState()
    val dismissed by rememberUpdatedState(onDismiss)
    LaunchedEffect(swipe.currentValue) {
        if (swipe.currentValue != SwipeToDismissBoxValue.Settled) dismissed()
    }
    val dismissLabel = stringResource(R.string.wizard_proton_dismiss)
    SwipeToDismissBox(state = swipe, backgroundContent = {}) {
        Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
            shape = MaterialTheme.shapes.medium,
            shadowElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = dismissLabel, onClick = onDismiss),
        ) {
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp))
        }
    }
}

@Composable
private fun MullvadAccount(account: String, onChange: (String) -> Unit) {
    Text(stringResource(R.string.wizard_mullvad_intro))
    Field(stringResource(R.string.wizard_mullvad_account_number), account, onChange, KeyboardType.NumberPassword, secret = true)
}

@Composable
private fun ProtonAccount(form: ProtonForm, viewModel: WizardViewModel) {
    when (form.phase) {
        ProtonForm.Phase.SIGN_IN -> {
            Text(stringResource(R.string.wizard_proton_credentials), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.wizard_proton_unofficial), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Field(stringResource(R.string.wizard_proton_username), form.username, { v -> viewModel.updateProton { it.copy(username = v) } }, KeyboardType.Email)
            Field(stringResource(R.string.wizard_proton_password), form.password, { v -> viewModel.updateProton { it.copy(password = v) } }, KeyboardType.Password, secret = true)
            BusyButton(stringResource(R.string.wizard_proton_sign_in), form.busy) { viewModel.signInProton() }
        }
        ProtonForm.Phase.CODE -> {
            Text(stringResource(R.string.wizard_proton_code_prompt))
            Field(stringResource(R.string.wizard_proton_code), form.code, { v -> viewModel.updateProton { it.copy(code = v) } }, KeyboardType.NumberPassword)
            BusyButton(stringResource(R.string.wizard_proton_continue), form.busy, viewModel::submitProtonCode)
            TextButton(onClick = viewModel::signOutProton) { Text(stringResource(R.string.wizard_proton_cancel)) }
        }
        ProtonForm.Phase.SIGNED_IN -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.wizard_proton_signed_in, form.username.trim()), modifier = Modifier.weight(1f))
                TextButton(onClick = viewModel::signOutProton) { Text(stringResource(R.string.wizard_proton_sign_out)) }
            }
            Text(stringResource(R.string.wizard_proton_netshield), style = MaterialTheme.typography.titleSmall)
            for ((level, label) in listOf(
                Proton.NetShield.OFF to R.string.wizard_proton_netshield_off,
                Proton.NetShield.MALWARE to R.string.wizard_proton_netshield_malware,
                Proton.NetShield.MALWARE_ADS_TRACKERS to R.string.wizard_proton_netshield_all,
            )) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .selectable(form.netShield == level, role = Role.RadioButton) { viewModel.updateProton { it.copy(netShield = level) } },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = form.netShield == level, onClick = null, modifier = Modifier.padding(12.dp))
                    Text(stringResource(label))
                }
            }
        }
    }
}

@Composable
private fun BusyButton(label: String, busy: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
        if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(label)
    }
}

/**
 * Proton's CAPTCHA page. It reports the solved token with a window message
 * ({type: "pm_captcha", token}); a listener hands it to the app.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun CaptchaDialog(url: String, onResult: (String?) -> Unit) {
    val result by rememberUpdatedState(onResult)
    Dialog(
        onDismissRequest = { result(null) },
        properties = DialogProperties(usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Column {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.wizard_proton_captcha_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).padding(start = 8.dp))
                    TextButton(onClick = { result(null) }) { Text(stringResource(R.string.wizard_proton_cancel)) }
                }
                AndroidView(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    factory = { context ->
                        val main = Handler(Looper.getMainLooper())
                        WebView(context).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            addJavascriptInterface(object {
                                @JavascriptInterface
                                fun post(message: String) {
                                    captchaToken(message)?.let { token -> main.post { result(token) } }
                                }
                            }, "PathfinderCaptcha")
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                                    request.url.scheme != "https"

                                override fun onPageFinished(view: WebView, url: String?) {
                                    view.evaluateJavascript(CAPTCHA_LISTENER, null)
                                }
                            }
                            loadUrl(url)
                        }
                    },
                    onRelease = { it.destroy() },
                )
            }
        }
    }
}

private const val CAPTCHA_LISTENER = """
(function () {
  if (window.__pathfinderCaptcha) return;
  window.__pathfinderCaptcha = true;
  window.addEventListener('message', function (e) {
    var d = e.data;
    try { if (typeof d === 'string') d = JSON.parse(d); } catch (x) { return; }
    if (d && (d.type === 'pm_captcha' || d.type === 'proton_captcha' || d.type === 'HUMAN_VERIFICATION_SUCCESS')) {
      PathfinderCaptcha.post(JSON.stringify(d));
    }
  });
})();
"""

/** The token in a CAPTCHA message: `token`, or `payload.token`. */
internal fun captchaToken(message: String): String? {
    val data = runCatching { Json.parseToJsonElement(message).jsonObject }.getOrNull() ?: return null
    return data["token"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        ?: (data["payload"] as? JsonObject)?.get("token")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
}

/** A country or city: the box ticks all its servers, the rest of the row opens it. */
@Composable
private fun GroupRow(
    level: Int,
    label: String,
    chosen: Int,
    total: Int,
    selection: Selection,
    expanded: Boolean,
    onToggle: () -> Unit,
    onExpand: (() -> Unit)?,
) {
    val count = if (chosen == 0) pluralStringResource(R.plurals.wizard_mullvad_servers, total, total) else stringResource(R.string.wizard_mullvad_count, chosen, total)
    val expandedText = stringResource(if (expanded) R.string.wizard_mullvad_expanded else R.string.wizard_mullvad_collapsed)
    val selectLabel = stringResource(R.string.wizard_mullvad_select, label)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .then(
                if (onExpand != null) {
                    Modifier.clickable(onClick = onExpand).semantics { stateDescription = expandedText }
                } else {
                    Modifier.clickable(onClick = onToggle)
                },
            )
            .padding(start = (level * 24).dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TriStateCheckbox(
            state = when (selection) {
                Selection.NONE -> ToggleableState.Off
                Selection.SOME -> ToggleableState.Indeterminate
                Selection.ALL -> ToggleableState.On
            },
            onClick = onToggle,
            modifier = Modifier.semantics { contentDescription = selectLabel },
        )
        Text(
            label,
            style = if (level == 0) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        Text(count, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (onExpand != null) {
            Icon(
                PathfinderIcons.ExpandMore,
                contentDescription = null,
                modifier = Modifier.padding(horizontal = 12.dp).rotate(if (expanded) 180f else 0f),
            )
        }
    }
}
