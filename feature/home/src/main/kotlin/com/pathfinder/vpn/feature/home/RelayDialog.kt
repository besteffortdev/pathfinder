package com.pathfinder.vpn.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.pathfinder.vpn.core.designsystem.PathfinderSwitch
import com.pathfinder.vpn.core.designsystem.SecureDialogProperties
import com.pathfinder.vpn.core.model.Profile
import com.pathfinder.vpn.core.model.Protocol
import com.pathfinder.vpn.core.model.Transport
import com.pathfinder.vpn.core.model.TransportEndpoints
import com.pathfinder.vpn.core.model.transportProblem
import com.pathfinder.vpn.tunnel.api.Relay
import com.pathfinder.vpn.tunnel.api.RelayStats
import kotlinx.coroutines.Job
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Basic auth for the relay's upgrade request. */
data class RelayCredentials(val username: String, val password: String)

/** A profile's WebSocket relay settings (test, credentials, certificate); read-only with a [readOnlyReason]. */
@Composable
internal fun RelayDialog(
    profile: Profile,
    readOnlyReason: String?,
    loadCredentials: suspend () -> RelayCredentials?,
    onTest: suspend (Transport.WebSocket, RelayCredentials?) -> String,
    chooseCertificate: suspend (String?, String?) -> String?,
    onSave: (Transport.WebSocket?, RelayCredentials?) -> Unit,
    onDismiss: () -> Unit,
) {
    val current = profile.network.transport as? Transport.WebSocket
    val editable = readOnlyReason == null
    var certAlias by remember { mutableStateOf(current?.clientCertAlias) }
    var maskFrames by remember { mutableStateOf(current?.maskFrames ?: true) }
    var url by remember { mutableStateOf(current?.url.orEmpty()) }
    var target by remember { mutableStateOf(current?.target.orEmpty()) }
    var mode by remember { mutableStateOf(current?.mode ?: Transport.WebSocket.Mode.AUTO) }
    var sni by remember { mutableStateOf(current?.sni.orEmpty()) }
    var pin by remember { mutableStateOf(current?.serverCertPin.orEmpty()) }
    var headers by remember { mutableStateOf(current?.headers.orEmpty().entries.joinToString("\n") { "${it.key}: ${it.value}" }) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var tried by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        loadCredentials()?.let {
            username = it.username
            password = it.password
        }
    }

    val parsedHeaders = parseHeaders(headers)
    val credentials = RelayCredentials(username.trim(), password).takeIf { it.username.isNotEmpty() }
    val transport = Transport.WebSocket(
        url = url.trim(),
        target = target.trim().ifEmpty { null },
        mode = mode,
        sni = sni.trim().ifEmpty { null },
        headers = parsedHeaders.orEmpty(),
        serverCertPin = pin.trim().ifEmpty { null },
        pingSec = current?.pingSec,
        clientCertAlias = certAlias,
        maskFrames = maskFrames,
    )
    val problem = when {
        parsedHeaders == null -> stringResource(R.string.home_relay_headers_error)
        ':' in username -> stringResource(R.string.home_relay_username_error)
        else -> transportProblem(transport, profile.settings)
    }
    val defaultTarget = TransportEndpoints.target(profile.settings)

    AlertDialog(
        onDismissRequest = onDismiss,
        // The URL's path and the password are secrets.
        properties = SecureDialogProperties,
        title = { Text(stringResource(R.string.home_relay_title, profile.name)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.home_relay_explained), style = MaterialTheme.typography.bodySmall)
                readOnlyReason?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
                RelayField(url, { url = it }, stringResource(R.string.home_relay_url), placeholder = "wss://relay.example.com/secret", enabled = editable)
                RelayField(
                    target, { target = it }, stringResource(R.string.home_relay_target),
                    placeholder = defaultTarget, help = stringResource(R.string.home_relay_target_help), enabled = editable,
                )
                Text(stringResource(R.string.home_relay_carries), style = MaterialTheme.typography.labelLarge)
                listOfNotNull(
                    Transport.WebSocket.Mode.AUTO to stringResource(R.string.home_relay_mode_auto),
                    Transport.WebSocket.Mode.UDP to "UDP",
                    (Transport.WebSocket.Mode.TCP to "TCP").takeIf { profile.protocol == Protocol.OPENVPN || mode == Transport.WebSocket.Mode.TCP },
                ).forEach { (option, label) ->
                    Row(
                        Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp).selectable(selected = mode == option, enabled = editable, role = Role.RadioButton, onClick = { mode = option })
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = mode == option, onClick = null, enabled = editable)
                        Text(label)
                    }
                }
                Text(stringResource(R.string.home_relay_advanced), style = MaterialTheme.typography.labelLarge)
                RelayField(sni, { sni = it }, stringResource(R.string.home_relay_sni), help = stringResource(R.string.home_relay_sni_help), enabled = editable)
                RelayField(pin, { pin = it }, stringResource(R.string.home_relay_pin), placeholder = "pin-sha256:…", uri = false, enabled = editable)
                RelayField(username, { username = it }, stringResource(R.string.home_relay_username), uri = false, enabled = editable)
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.home_password)) },
                    enabled = editable,
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                )
                OutlinedTextField(
                    value = headers,
                    onValueChange = { headers = it },
                    label = { Text(stringResource(R.string.home_relay_headers)) },
                    placeholder = { Text("X-Name: value") },
                    supportingText = { Text(stringResource(R.string.home_relay_headers_help)) },
                    enabled = editable,
                    minLines = 2,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                )
                // A switch row: the whole row toggles (48 dp), the switch itself only shows the state.
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(value = !maskFrames, enabled = editable, role = Role.Switch, onValueChange = { maskFrames = !it }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.home_relay_unmasked))
                        Text(stringResource(R.string.home_relay_unmasked_help), style = MaterialTheme.typography.bodySmall)
                    }
                    PathfinderSwitch(checked = !maskFrames, onCheckedChange = null, enabled = editable)
                }
                Text(stringResource(R.string.home_relay_cert), style = MaterialTheme.typography.labelLarge)
                Text(
                    certAlias?.let { stringResource(R.string.home_relay_cert_preferred, it) } ?: stringResource(R.string.home_relay_cert_auto),
                    style = MaterialTheme.typography.bodySmall,
                )
                // Also on a read-only relay: picking only gives the app access to the certificate (the
                // automatic choice then finds it); it is saved as preferred only when editable.
                var granted by remember { mutableStateOf<String?>(null) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        scope.launch {
                            chooseCertificate(certAlias, relayServer(url))?.let { if (editable) certAlias = it else granted = it }
                        }
                    }) { Text(stringResource(R.string.home_relay_cert_choose)) }
                    if (editable && certAlias != null) TextButton(onClick = { certAlias = null }) { Text(stringResource(R.string.home_relay_cert_auto_button)) }
                }
                granted?.let { Text(stringResource(R.string.home_relay_cert_granted, it), style = MaterialTheme.typography.bodySmall) }
                if (tried && problem != null) {
                    Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(
                    onClick = {
                        tried = true
                        if (problem != null) return@OutlinedButton
                        testResult = null
                        testing = scope.launch {
                            testResult = onTest(transport, credentials)
                            testing = null
                        }
                    },
                    // Read-only: a test would go through the running VPN, not the way the relay goes.
                    enabled = editable && testing == null && url.isNotBlank(),
                ) { Text(if (testing != null) stringResource(R.string.home_relay_testing) else stringResource(R.string.home_relay_test)) }
                testResult?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            if (editable) {
                TextButton(onClick = {
                    tried = true
                    if (problem == null) {
                        onSave(transport, credentials)
                        onDismiss()
                    }
                }) { Text(stringResource(R.string.home_save)) }
            } else {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.home_relay_close)) }
            }
        },
        dismissButton = {
            if (editable) {
                Row {
                    if (current != null) TextButton(onClick = { onSave(null, null); onDismiss() }) { Text(stringResource(R.string.home_relay_remove)) }
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.home_cancel)) }
                }
            }
        },
    )
}

/** host:port of a ws:// or wss:// URL, for the certificate picker; null when it has none. */
private fun relayServer(url: String): String? {
    val text = url.trim()
    val authority = text.substringAfter("://", "").substringBefore('/').substringBefore('?').ifEmpty { return null }
    if (':' in authority.substringAfterLast(']')) return authority
    return authority + if (text.startsWith("ws://", ignoreCase = true)) ":80" else ":443"
}

@Composable
private fun RelayField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    placeholder: String? = null,
    help: String? = null,
    uri: Boolean = true,
    enabled: Boolean = true,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        enabled = enabled,
        placeholder = placeholder?.let { { Text(it) } },
        supportingText = help?.let { { Text(it) } },
        singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = if (uri) KeyboardType.Uri else KeyboardType.Text),
    )
}

/** "Name: value" per line; null when a line isn't one. */
internal fun parseHeaders(text: String): Map<String, String>? {
    val token = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")
    return text.lines().map { it.trim() }.filter { it.isNotEmpty() }.associate { line ->
        val name = line.substringBefore(':', "").trim()
        if (!token.matches(name)) return null
        name to line.substringAfter(':').trim()
    }
}

/** Under the health box while connected through a relay: where to, and how it holds up. */
@Composable
internal fun RelayBox(relay: Relay, modifier: Modifier = Modifier) {
    var stats by remember(relay) { mutableStateOf<RelayStats?>(null) }
    var error by remember(relay) { mutableStateOf("") }
    // Only while the screen is visible, as in HealthBox: delay() doesn't pause with the activity.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(relay, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                stats = runCatching { relay.stats() }.getOrNull()
                error = runCatching { relay.lastError() }.getOrDefault("")
                delay(2_000)
            }
        }
    }
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .clip(MaterialTheme.shapes.small)
            .background(colors.surfaceVariant)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(stringResource(R.string.home_relay_box_title, relay.server), style = MaterialTheme.typography.titleSmall)
        Text(
            stringResource(R.string.home_relay_box_target, relay.target, relay.mode.name),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        stats?.let { s ->
            // The check at start is not counted: the first WebSocket is the engine's, the rest reconnects.
            val reconnects = (s.connects - 1).coerceAtLeast(0)
            if (reconnects > 0 || s.failures > 0) {
                Text(
                    stringResource(R.string.home_relay_box_reconnects, reconnects, s.failures),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        stats?.refused?.takeIf { it > 0 }?.let {
            Text(stringResource(R.string.home_relay_box_refused, it), style = MaterialTheme.typography.bodySmall, color = colors.error)
        }
        if (error.isNotBlank()) {
            Text(stringResource(R.string.home_relay_box_error, error), style = MaterialTheme.typography.bodySmall, color = colors.error)
        }
    }
}
