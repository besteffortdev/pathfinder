package com.example.pathfinder_vpn.feature.wizard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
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
import com.example.pathfinder_vpn.core.model.ProtocolSettings.Ikev2

/** Server, server CA, then the fields of the chosen authentication; proposals under "Advanced". */
@Composable
internal fun Ikev2Step(
    form: Ikev2Form,
    onChange: ((Ikev2Form) -> Ikev2Form) -> Unit,
    onPickCa: () -> Unit,
    onInstallPkcs12: () -> Unit,
    onChooseCert: () -> Unit,
    onNext: () -> Unit,
) {
    form.warnings.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }

    Text("Server", style = MaterialTheme.typography.titleMedium)
    Field("Server address", form.server, { v -> onChange { it.copy(server = v) } })
    Field("Port", form.port, { v -> onChange { it.copy(port = v) } }, KeyboardType.Number)
    Field("Server identity (optional)", form.remoteId, { v -> onChange { it.copy(remoteId = v) } })
    Text(
        "Server CA: " + (form.caLabel ?: "system and installed CAs"),
        style = MaterialTheme.typography.bodyMedium,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onPickCa) { Text("CA certificate file") }
        if (form.caPem != null) TextButton(onClick = { onChange { it.copy(caPem = null, caLabel = null) } }) { Text("Use system CAs") }
    }

    Text("Authentication", style = MaterialTheme.typography.titleMedium)
    Ikev2AuthType.entries.forEach { type ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(form.authType == type, role = Role.RadioButton, onClick = { onChange { it.copy(authType = type) } }),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = form.authType == type, onClick = null)
            Text(type.label, modifier = Modifier.padding(start = 8.dp))
        }
    }
    val type = form.authType
    Field(
        if (type == Ikev2AuthType.PSK) "Local identity, e.g. device@example.com (optional)" else "Local identity (optional)",
        form.localId, { v -> onChange { it.copy(localId = v) } },
    )
    if (type == Ikev2AuthType.PSK) {
        Field("Pre-shared key", form.psk, { v -> onChange { it.copy(psk = v) } }, KeyboardType.Password, secret = true)
    }
    if (type.eap) {
        Field("Username", form.username, { v -> onChange { it.copy(username = v) } }, KeyboardType.Text)
        Field("Password", form.password, { v -> onChange { it.copy(password = v) } }, KeyboardType.Password, secret = true)
    }
    if (type.certificate) {
        Text("Client certificate: ${form.certAlias ?: "none"}", style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (form.pkcs12 != null) Button(onClick = onInstallPkcs12) { Text("Install the profile's certificate") }
            OutlinedButton(onClick = onChooseCert) { Text(if (form.certAlias == null) "Choose" else "Choose another") }
        }
    }

    var advanced by rememberSaveable { mutableStateOf(form.ikeProposal.isNotEmpty() || form.espProposal.isNotEmpty() || !form.mobike || form.postQuantum != Ikev2.PostQuantum.OFF) }
    TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide advanced settings" else "Advanced settings") }
    if (advanced) {
        Field("IKE proposal, e.g. aes256-sha256-modp2048 (optional)", form.ikeProposal, { v -> onChange { it.copy(ikeProposal = v) } })
        Field("ESP proposal, e.g. aes256gcm16 (optional)", form.espProposal, { v -> onChange { it.copy(espProposal = v) } })
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(form.mobike, role = Role.Checkbox, onValueChange = { v -> onChange { it.copy(mobike = v) } }),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Checkbox(checked = form.mobike, onCheckedChange = null)
            Text("MOBIKE (keep the connection when the network changes)")
        }
        PostQuantumChoice(form.postQuantum, customProposal = form.ikeProposal.isNotBlank()) { v -> onChange { it.copy(postQuantum = v) } }
    }
    Button(onClick = onNext, modifier = Modifier.fillMaxWidth()) { Text("Next") }
}

/** Hybrid ML-KEM on top of the classic key exchange; a custom IKE proposal replaces it. */
@Composable
private fun PostQuantumChoice(value: Ikev2.PostQuantum, customProposal: Boolean, onChange: (Ikev2.PostQuantum) -> Unit) {
    Text("Post-quantum key exchange (ML-KEM)", style = MaterialTheme.typography.titleSmall)
    listOf(
        Ikev2.PostQuantum.OFF to "Off",
        Ikev2.PostQuantum.PREFER to "When the server supports it",
        Ikev2.PostQuantum.REQUIRE to "Required: don't connect without it",
    ).forEach { (mode, label) ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(value == mode, enabled = !customProposal, role = Role.RadioButton, onClick = { onChange(mode) }),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = value == mode, onClick = null, enabled = !customProposal)
            Text(label, modifier = Modifier.padding(start = 8.dp))
        }
    }
    Text(
        if (customProposal) {
            "The IKE proposal above is used as written: add ke1_mlkem768 to it yourself."
        } else {
            "Protects today's traffic against decryption by a future quantum computer. The server needs strongSwan 6 " +
                "(or another IKEv2 server with RFC 9370) and ML-KEM in its IKE proposal."
        },
        style = MaterialTheme.typography.bodySmall,
    )
}
