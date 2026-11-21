package com.example.pathfinder_vpn.feature.wizard

import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.heightIn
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
    Text(stringResource(R.string.wizard_server_type), style = MaterialTheme.typography.titleMedium)
    Flavor.entries.forEach { flavor ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp).selectable(form.flavor == flavor, role = Role.RadioButton, onClick = { onChange { it.copy(flavor = flavor) } }),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = form.flavor == flavor, onClick = null)
            Text(flavor.label, modifier = Modifier.padding(start = 8.dp))
        }
    }

    Text(stringResource(R.string.wizard_server), style = MaterialTheme.typography.titleMedium)
    Field(stringResource(R.string.wizard_server_e_g_vpn_example_com), form.server, { v -> onChange { it.copy(server = v) } }, KeyboardType.Uri)
    Field(form.flavor.groupLabel, form.group, { v -> onChange { it.copy(group = v) } })

    Text(stringResource(R.string.wizard_sign_in_2), style = MaterialTheme.typography.titleMedium)
    Field(stringResource(R.string.wizard_username), form.username, { v -> onChange { it.copy(username = v) } }, KeyboardType.Text)
    Field(stringResource(R.string.wizard_password), form.password, { v -> onChange { it.copy(password = v) } }, KeyboardType.Password, secret = true)
    Text(
        stringResource(R.string.wizard_optional_leave_them_empty_to_type),
        style = MaterialTheme.typography.bodySmall,
    )

    Text(stringResource(R.string.wizard_client_certificate_optional), style = MaterialTheme.typography.titleMedium)
    if (form.pkcs12 == null) {
        OutlinedButton(onClick = onPickCertificate) { Text(stringResource(R.string.wizard_choose_a_pkcs_12_file_p12)) }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(form.pkcs12Name, modifier = Modifier.weight(1f))
            TextButton(onClick = { onChange { it.copy(pkcs12 = null, pkcs12Name = "", pkcs12Password = "") } }) { Text(stringResource(R.string.wizard_remove)) }
        }
        Field(stringResource(R.string.wizard_certificate_password), form.pkcs12Password, { v -> onChange { it.copy(pkcs12Password = v) } }, KeyboardType.Password, secret = true)
    }
    Text(
        stringResource(R.string.wizard_the_certificate_and_its_key_are),
        style = MaterialTheme.typography.bodySmall,
    )

    var advanced by rememberSaveable { mutableStateOf(form.serverCertPin.isNotEmpty()) }
    TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) stringResource(R.string.wizard_hide_advanced_settings) else stringResource(R.string.wizard_advanced_settings)) }
    if (advanced) {
        Field(stringResource(R.string.wizard_server_certificate_pin_optional), form.serverCertPin, { v -> onChange { it.copy(serverCertPin = v) } })
        Text(
            stringResource(R.string.wizard_with_a_pin_only_that_certificate),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    Button(onClick = onNext, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.wizard_next)) }
}
