package com.example.pathfinder_vpn.feature.wizard

import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.heightIn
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

    Text(stringResource(R.string.wizard_server), style = MaterialTheme.typography.titleMedium)
    Field(stringResource(R.string.wizard_server_address), form.server, { v -> onChange { it.copy(server = v) } })
    Field(stringResource(R.string.wizard_port), form.port, { v -> onChange { it.copy(port = v) } }, KeyboardType.Number)
    Field(stringResource(R.string.wizard_server_identity_optional), form.remoteId, { v -> onChange { it.copy(remoteId = v) } })
    Text(
        stringResource(R.string.wizard_server_ca) + (form.caLabel ?: stringResource(R.string.wizard_system_and_installed_cas)),
        style = MaterialTheme.typography.bodyMedium,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onPickCa) { Text(stringResource(R.string.wizard_ca_certificate_file)) }
        if (form.caPem != null) TextButton(onClick = { onChange { it.copy(caPem = null, caLabel = null) } }) { Text(stringResource(R.string.wizard_use_system_cas)) }
    }

    Text(stringResource(R.string.wizard_authentication), style = MaterialTheme.typography.titleMedium)
    Ikev2AuthType.entries.forEach { type ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp).selectable(form.authType == type, role = Role.RadioButton, onClick = { onChange { it.copy(authType = type) } }),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = form.authType == type, onClick = null)
            Text(type.label, modifier = Modifier.padding(start = 8.dp))
        }
    }
    val type = form.authType
    Field(
        if (type == Ikev2AuthType.PSK) stringResource(R.string.wizard_local_identity_e_g_device_example) else stringResource(R.string.wizard_local_identity_optional),
        form.localId, { v -> onChange { it.copy(localId = v) } },
    )
    if (type == Ikev2AuthType.PSK) {
        Field(stringResource(R.string.wizard_pre_shared_key), form.psk, { v -> onChange { it.copy(psk = v) } }, KeyboardType.Password, secret = true)
    }
    if (type.eap) {
        Field(stringResource(R.string.wizard_username), form.username, { v -> onChange { it.copy(username = v) } }, KeyboardType.Text)
        Field(stringResource(R.string.wizard_password), form.password, { v -> onChange { it.copy(password = v) } }, KeyboardType.Password, secret = true)
    }
    if (type.certificate) {
        Text(stringResource(R.string.wizard_client_certificate_is, form.certAlias ?: stringResource(R.string.wizard_none)), style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (form.pkcs12 != null) Button(onClick = onInstallPkcs12) { Text(stringResource(R.string.wizard_install_the_profile_s_certificate)) }
            OutlinedButton(onClick = onChooseCert) { Text(if (form.certAlias == null) stringResource(R.string.wizard_choose) else stringResource(R.string.wizard_choose_another)) }
        }
    }

    var advanced by rememberSaveable { mutableStateOf(form.ikeProposal.isNotEmpty() || form.espProposal.isNotEmpty() || !form.mobike || form.postQuantum != Ikev2.PostQuantum.OFF) }
    TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) stringResource(R.string.wizard_hide_advanced_settings) else stringResource(R.string.wizard_advanced_settings)) }
    if (advanced) {
        Field(stringResource(R.string.wizard_ike_proposal_e_g_aes256_sha256), form.ikeProposal, { v -> onChange { it.copy(ikeProposal = v) } })
        Field(stringResource(R.string.wizard_esp_proposal_e_g_aes256gcm16_optional), form.espProposal, { v -> onChange { it.copy(espProposal = v) } })
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp).toggleable(form.mobike, role = Role.Checkbox, onValueChange = { v -> onChange { it.copy(mobike = v) } }),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Checkbox(checked = form.mobike, onCheckedChange = null)
            Text(stringResource(R.string.wizard_mobike_keep_the_connection_when_the))
        }
        PostQuantumChoice(form.postQuantum, customProposal = form.ikeProposal.isNotBlank()) { v -> onChange { it.copy(postQuantum = v) } }
    }
    Button(onClick = onNext, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.wizard_next)) }
}

/** Hybrid ML-KEM on top of the classic key exchange; a custom IKE proposal replaces it. */
@Composable
private fun PostQuantumChoice(value: Ikev2.PostQuantum, customProposal: Boolean, onChange: (Ikev2.PostQuantum) -> Unit) {
    Text(stringResource(R.string.wizard_post_quantum_key_exchange_ml_kem), style = MaterialTheme.typography.titleSmall)
    listOf(
        Ikev2.PostQuantum.OFF to stringResource(R.string.wizard_off),
        Ikev2.PostQuantum.PREFER to stringResource(R.string.wizard_when_the_server_supports_it),
        Ikev2.PostQuantum.REQUIRE to stringResource(R.string.wizard_required_don_t_connect_without_it),
    ).forEach { (mode, label) ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp).selectable(value == mode, enabled = !customProposal, role = Role.RadioButton, onClick = { onChange(mode) }),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = value == mode, onClick = null, enabled = !customProposal)
            Text(label, modifier = Modifier.padding(start = 8.dp))
        }
    }
    Text(
        if (customProposal) {
            stringResource(R.string.wizard_the_ike_proposal_above_is_used)
        } else {
            stringResource(R.string.wizard_protects_today_s_traffic_against_decryption)
        },
        style = MaterialTheme.typography.bodySmall,
    )
}
