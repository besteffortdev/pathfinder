package com.example.pathfinder_vpn.feature.failover

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.example.pathfinder_vpn.core.designsystem.PathfinderTopBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.pathfinder_vpn.core.model.RuntimeFailureAction

/** Create or edit a failover group: profiles in priority order, plus how failures are handled. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupEditorScreen(onDone: () -> Unit, viewModel: GroupEditorViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.saved) { if (state.saved) onDone() }
    val editable = !state.locked

    Scaffold(
        topBar = {
            PathfinderTopBar(
                title = { Text(if (state.isNew) "New failover group" else state.name.ifBlank { "Failover group" }) },
                navigationIcon = { TextButton(onClick = onDone) { Text("Back") } },
                actions = { if (editable && state.loaded) TextButton(onClick = viewModel::save) { Text("Save") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (state.locked) Note("Set by your organization.")
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            OutlinedTextField(
                value = state.name,
                onValueChange = { value -> viewModel.edit { it.copy(name = value) } },
                label = { Text("Name") },
                singleLine = true,
                enabled = editable,
                modifier = Modifier.fillMaxWidth(),
            )

            Section("Profiles, tried in this order")
            if (state.members.isEmpty()) Note("Add profiles below.")
            state.members.forEachIndexed { index, id ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${index + 1}. ${state.name(id)}", modifier = Modifier.weight(1f))
                    if (editable) {
                        TextButton(onClick = { viewModel.move(id, -1) }, enabled = index > 0) { Text("Up") }
                        TextButton(onClick = { viewModel.move(id, 1) }, enabled = index < state.members.lastIndex) { Text("Down") }
                        TextButton(onClick = { viewModel.remove(id) }) { Text("Remove") }
                    }
                }
            }
            if (editable && state.candidates.isNotEmpty()) {
                Note("Add:")
                state.candidates.forEach { profile ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(profile.name, modifier = Modifier.weight(1f))
                        TextButton(onClick = { viewModel.add(profile.id) }) { Text("Add") }
                    }
                }
            }

            Section("How to tell a profile works")
            Choice("The server answers (WireGuard handshake)", state.check == CheckType.HANDSHAKE, editable) {
                viewModel.edit { it.copy(check = CheckType.HANDSHAKE) }
            }
            Choice("A web address answers through the VPN", state.check == CheckType.HTTP, editable) {
                viewModel.edit { it.copy(check = CheckType.HTTP) }
            }
            if (state.check == CheckType.HTTP) {
                Field("Address, e.g. https://intranet.example.com/health", state.url, editable) { v -> viewModel.edit { it.copy(url = v) } }
                Note("It must answer 204 No Content.")
            }
            Choice("A name resolves through the VPN", state.check == CheckType.DNS, editable) {
                viewModel.edit { it.copy(check = CheckType.DNS) }
            }
            if (state.check == CheckType.DNS) {
                Field("Name, e.g. intranet.example.com", state.hostname, editable) { v -> viewModel.edit { it.copy(hostname = v) } }
            }
            Field("Seconds per attempt", state.connectTimeout, editable, KeyboardType.Number) { v -> viewModel.edit { it.copy(connectTimeout = v) } }

            Section("When a connected profile stops working")
            listOf(
                RuntimeFailureAction.NEXT to "Try the next profile",
                RuntimeFailureAction.RETRY_SAME to "Reconnect the same profile first",
                RuntimeFailureAction.STOP to "Stop",
            ).forEach { (action, label) ->
                Choice(label, state.onRuntimeFailure == action, editable) { viewModel.edit { it.copy(onRuntimeFailure = action) } }
            }
            Row(
                Modifier.fillMaxWidth()
                    .toggleable(state.failBack, enabled = editable, role = Role.Switch) { v -> viewModel.edit { it.copy(failBack = v) } }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Return to a higher profile")
                    Text("Every 5 minutes, try the profiles above the current one. Traffic pauses briefly.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = state.failBack, onCheckedChange = null, enabled = editable)
            }
        }
    }
}

@Composable
private fun Section(title: String) =
    Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodySmall)

@Composable
private fun Choice(label: String, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(label)
    }
}

@Composable
private fun Field(label: String, value: String, enabled: Boolean, type: KeyboardType = KeyboardType.Uri, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = type),
        modifier = Modifier.fillMaxWidth(),
    )
}
