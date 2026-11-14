package com.example.pathfinder_vpn.feature.wizard

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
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

/**
 * NetBird: a device name and "Sign in" (browser, NetBird cloud), or "Manual setup" for a
 * self-hosted server and a setup key. While signing in, only the waiting state shows.
 */
@Composable
internal fun NetbirdStep(
    form: NetbirdForm,
    signIn: NetbirdSignInState,
    editing: Boolean,
    onChange: ((NetbirdForm) -> NetbirdForm) -> Unit,
    onSignIn: () -> Unit,
    onCancelSignIn: () -> Unit,
    onNext: () -> Unit,
) {
    if (signIn is NetbirdSignInState.Waiting) {
        Waiting(signIn.url, onCancelSignIn)
        return
    }
    if (form.manual) {
        Text("Manual setup", style = MaterialTheme.typography.titleMedium)
        Field("Server URL (empty: NetBird cloud)", form.managementUrl, { v -> onChange { it.copy(managementUrl = v) } }, KeyboardType.Uri)
        Text("The management URL of a self-hosted NetBird, e.g. https://netbird.example.com.", style = MaterialTheme.typography.bodySmall)
        Field("Setup key (optional)", form.setupKey, { v -> onChange { it.copy(setupKey = v) } }, KeyboardType.Password, secret = true)
        Text(
            "A key from the dashboard (Setup Keys) joins this phone on its first connection, without signing in. " +
                "Without a key, sign in with your browser.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    Field("Device name (optional)", form.deviceName, { v -> onChange { it.copy(deviceName = v) } })
    Text("How this phone appears in the dashboard. Empty: the phone's name.", style = MaterialTheme.typography.bodySmall)

    when {
        editing -> Button(onClick = onNext, modifier = Modifier.fillMaxWidth()) { Text("Next") }
        form.signsIn -> Button(onClick = onSignIn, modifier = Modifier.fillMaxWidth()) { Text("Sign in") }
        else -> Button(onClick = onNext, modifier = Modifier.fillMaxWidth()) { Text("Next") }
    }
    if (!form.manual) {
        Text("Opens NetBird's sign-in page in your browser.", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { onChange { it.copy(manual = true) } }) { Text("Manual setup") }
    }
    Text("Firewall and ad blocking don't apply to NetBird connections yet.", style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Waiting(url: String?, onCancel: () -> Unit) {
    val context = LocalContext.current
    val open = { page: String ->
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page)))
        } catch (_: ActivityNotFoundException) {
            // The text says what to do.
        }
    }
    LaunchedEffect(url) { url?.let(open) }
    Text("Sign in to NetBird", style = MaterialTheme.typography.titleMedium)
    CircularProgressIndicator()
    Text(
        if (url == null) "Contacting the server…"
        else "Continue in your browser. This page goes on once you have signed in.",
    )
    if (url != null) OutlinedButton(onClick = { open(url) }, modifier = Modifier.fillMaxWidth()) { Text("Open the browser again") }
    TextButton(onClick = onCancel) { Text("Cancel") }
}
