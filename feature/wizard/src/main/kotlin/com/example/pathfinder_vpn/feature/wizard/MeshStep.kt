package com.example.pathfinder_vpn.feature.wizard

import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import com.example.pathfinder_vpn.core.designsystem.openBrowserPage

/**
 * NetBird or Tailscale: a device name and "Sign in" (browser, the vendor's service), or "Manual
 * setup" for another server and a join key. While signing in, only the waiting state shows.
 */
@Composable
internal fun MeshStep(
    form: MeshForm,
    signIn: MeshSignInState,
    editing: Boolean,
    onChange: ((MeshForm) -> MeshForm) -> Unit,
    onSignIn: () -> Unit,
    onCancelSignIn: () -> Unit,
    onNext: () -> Unit,
) {
    val mesh = form.mesh
    if (signIn is MeshSignInState.Waiting) {
        Waiting(mesh.title, signIn.url, onCancelSignIn)
        return
    }
    if (form.manual) {
        Text(stringResource(R.string.wizard_manual_setup), style = MaterialTheme.typography.titleMedium)
        Field(stringResource(mesh.serverLabel), form.serverUrl, { v -> onChange { it.copy(serverUrl = v) } }, KeyboardType.Uri)
        Text(stringResource(R.string.wizard_server_help_example, stringResource(mesh.serverHelp), mesh.serverExample), style = MaterialTheme.typography.bodySmall)
        Field(stringResource(R.string.wizard_optional, stringResource(mesh.keyLabel)), form.key, { v -> onChange { it.copy(key = v) } }, KeyboardType.Password, secret = true)
        Text(stringResource(R.string.wizard_without_a_key_sign_in_with, stringResource(mesh.keyHelp)), style = MaterialTheme.typography.bodySmall)
    }
    Field(stringResource(R.string.wizard_device_name_optional), form.deviceName, { v -> onChange { it.copy(deviceName = v) } })
    Text(stringResource(R.string.wizard_how_this_phone_appears_in_the, stringResource(mesh.console)), style = MaterialTheme.typography.bodySmall)

    when {
        editing -> Button(onClick = onNext, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.wizard_next)) }
        form.signsIn -> Button(onClick = onSignIn, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.wizard_sign_in)) }
        else -> Button(onClick = onNext, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.wizard_next)) }
    }
    if (!form.manual) {
        Text(stringResource(R.string.wizard_opens_s_sign_in_page_in, mesh.title), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { onChange { it.copy(manual = true) } }) { Text(stringResource(R.string.wizard_manual_setup)) }
    }
    Text(stringResource(R.string.wizard_firewall_and_ad_blocking_don_t, mesh.title), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Waiting(title: String, url: String?, onCancel: () -> Unit) {
    val context = LocalContext.current
    // In a Custom Tab, which the wizard closes again once the sign-in has succeeded.
    val open = { page: String -> context.openBrowserPage(page) }
    LaunchedEffect(url) { url?.let(open) }
    Text(stringResource(R.string.wizard_sign_in_to, title), style = MaterialTheme.typography.titleMedium)
    CircularProgressIndicator()
    Text(
        if (url == null) stringResource(R.string.wizard_contacting_the_server)
        else stringResource(R.string.wizard_continue_in_your_browser_this_page),
    )
    if (url != null) OutlinedButton(onClick = { open(url) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.wizard_open_the_browser_again)) }
    TextButton(onClick = onCancel) { Text(stringResource(R.string.wizard_cancel)) }
}
