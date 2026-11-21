package com.example.pathfinder_vpn.feature.wizard

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch

/** Network ID and what to accept from the network; planet and moons under "Advanced". */
@Composable
internal fun ZerotierStep(form: ZerotierForm, onChange: ((ZerotierForm) -> ZerotierForm) -> Unit, onNext: () -> Unit) {
    Text(stringResource(R.string.wizard_zt_network), style = MaterialTheme.typography.titleMedium)
    Field(stringResource(R.string.wizard_zt_network_id), form.networkId, { v -> onChange { it.copy(networkId = v) } })
    Text(stringResource(R.string.wizard_zt_authorize_hint), style = MaterialTheme.typography.bodySmall)

    Toggle(stringResource(R.string.wizard_zt_allow_default), stringResource(R.string.wizard_zt_allow_default_hint), form.allowDefault) { v -> onChange { it.copy(allowDefault = v) } }
    Toggle(stringResource(R.string.wizard_zt_allow_dns), stringResource(R.string.wizard_zt_allow_dns_hint), form.allowDns) { v -> onChange { it.copy(allowDns = v) } }

    var advanced by rememberSaveable { mutableStateOf(form.allowGlobal || form.planet.isNotEmpty() || form.moons.isNotEmpty()) }
    TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) stringResource(R.string.wizard_hide_advanced_settings) else stringResource(R.string.wizard_advanced_settings)) }
    if (advanced) {
        Toggle(stringResource(R.string.wizard_zt_allow_global), stringResource(R.string.wizard_zt_allow_global_hint), form.allowGlobal) { v -> onChange { it.copy(allowGlobal = v) } }
        OutlinedTextField(
            value = form.moons,
            onValueChange = { v -> onChange { it.copy(moons = v) } },
            label = { Text(stringResource(R.string.wizard_zt_moons)) },
            minLines = 2,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = form.planet,
            onValueChange = { v -> onChange { it.copy(planet = v) } },
            label = { Text(stringResource(R.string.wizard_zt_planet)) },
            minLines = 2,
            maxLines = 4,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(stringResource(R.string.wizard_zt_advanced_hint), style = MaterialTheme.typography.bodySmall)
    }
    Button(onClick = onNext, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.wizard_next)) }
}

@Composable
private fun Toggle(title: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title)
            Text(hint, style = MaterialTheme.typography.bodySmall)
        }
        PathfinderSwitch(checked = checked, onCheckedChange = null)
    }
}
