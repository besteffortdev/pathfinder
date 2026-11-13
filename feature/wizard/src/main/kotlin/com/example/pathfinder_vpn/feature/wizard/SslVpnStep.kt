package com.example.pathfinder_vpn.feature.wizard

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.pathfinder_vpn.core.model.ProtocolSettings.SslVpn.Flavor

/** Server type, server URL, group, credentials; certificate pin under "Advanced". */
@Composable
internal fun SslVpnStep(form: SslVpnForm, onChange: ((SslVpnForm) -> SslVpnForm) -> Unit, onPickCertificate: () -> Unit, onNext: () -> Unit) {
    Text("Server type", style = MaterialTheme.typography.titleMedium)
    Flavor.entries.forEach { flavor ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(form.flavor == flavor, role = Role.RadioButton, onClick = { onChange { it.copy(flavor = flavor) } }),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = form.flavor == flavor, onClick = null)
            Text(flavor.label, modifier = Modifier.padding(start = 8.dp))
        }
    }

    Text("Server", style = MaterialTheme.typography.titleMedium)
    Field("Server, e.g. vpn.example.com or https://vpn.example.com/group", form.server, { v -> onChange { it.copy(server = v) } }, KeyboardType.Uri)
    Field(form.flavor.groupLabel, form.group, { v -> onChange { it.copy(group = v) } })

    Text("Sign-in", style = MaterialTheme.typography.titleMedium)
    Field("Username", form.username, { v -> onChange { it.copy(username = v) } }, KeyboardType.Text)
    Field("Password", form.password, { v -> onChange { it.copy(password = v) } }, KeyboardType.Password, secret = true)
    Text(
        "Optional: leave them empty to type them at each connection. One-time codes, a second password and " +
            "browser sign-in (SAML) are asked when connecting.",
        style = MaterialTheme.typography.bodySmall,
    )

    Text("Client certificate (optional)", style = MaterialTheme.typography.titleMedium)
    if (form.pkcs12 == null) {
        OutlinedButton(onClick = onPickCertificate) { Text("Choose a PKCS#12 file (.p12, .pfx)") }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(form.pkcs12Name, modifier = Modifier.weight(1f))
            TextButton(onClick = { onChange { it.copy(pkcs12 = null, pkcs12Name = "", pkcs12Password = "") } }) { Text("Remove") }
        }
        Field("Certificate password", form.pkcs12Password, { v -> onChange { it.copy(pkcs12Password = v) } }, KeyboardType.Password, secret = true)
    }
    Text(
        "The certificate and its key are kept in this app's secure storage. Certificates installed in Android's " +
            "credential store can't be used for SSL VPN.",
        style = MaterialTheme.typography.bodySmall,
    )

    var advanced by rememberSaveable { mutableStateOf(form.serverCertPin.isNotEmpty()) }
    TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide advanced settings" else "Advanced settings") }
    if (advanced) {
        Field("Server certificate pin (optional)", form.serverCertPin, { v -> onChange { it.copy(serverCertPin = v) } })
        Text(
            "With a pin, only that certificate is accepted (for servers with a self-signed certificate). " +
                "A connection to an untrusted server shows its pin in the error.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    Button(onClick = onNext, modifier = Modifier.fillMaxWidth()) { Text("Next") }
}
