package com.example.pathfinder_vpn.feature.splittunnel

import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.Arrangement
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.Row
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.fillMaxSize
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.fillMaxWidth
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.imePadding
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.padding
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.lazy.LazyColumn
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.lazy.items
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.selection.selectable
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.selection.toggleable
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.text.KeyboardOptions
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.Checkbox
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.ExperimentalMaterial3Api
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.MaterialTheme
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.OutlinedTextField
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.RadioButton
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.Scaffold
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.Text
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.TextButton
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.designsystem.PathfinderTopBar
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.runtime.Composable
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.runtime.LaunchedEffect
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.runtime.getValue
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.ui.Alignment
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.ui.Modifier
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.ui.semantics.Role
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.ui.text.input.KeyboardType
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.ui.unit.dp
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.model.SplitTunnel.AppMode

/** Per-profile split tunneling (design section 7.2): which apps and which addresses use the VPN. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SplitTunnelScreen(onDone: () -> Unit, viewModel: SplitTunnelViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val policy by viewModel.policy.collectAsStateWithLifecycle()
    LaunchedEffect(state.saved) { if (state.saved) onDone() }
    val appsManaged = policy.splitTunnelAppMode != null
    val editable = !state.readOnly

    Scaffold(
        topBar = {
            PathfinderTopBar(
                title = { Text(state.profile?.name ?: "Split tunneling") },
                navigationIcon = { TextButton(onClick = onDone) { Text("Back") } },
                actions = { if (editable) TextButton(onClick = viewModel::save) { Text("Save") } },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding().padding(horizontal = 16.dp)) {
            item {
                if (state.readOnly) Note("Set by your organization with the profile.")
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Section("Which apps use the VPN")
                if (appsManaged) Note("Your organization decides this for every profile.")
                listOf(
                    AppMode.ALL to "All apps",
                    AppMode.INCLUDE_ONLY to "Only the selected apps",
                    AppMode.EXCLUDE to "All apps except the selected ones",
                ).forEach { (mode, label) ->
                    Choice(label, state.appMode == mode, editable && !appsManaged) { viewModel.edit { it.copy(appMode = mode) } }
                }
            }
            if (state.appMode != AppMode.ALL && !appsManaged) {
                item {
                    OutlinedTextField(
                        value = state.query,
                        onValueChange = viewModel::setQuery,
                        label = { Text("Search apps") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Toggle("Show system apps", state.showSystem, enabled = true, onChange = viewModel::setShowSystem)
                    if (state.apps.isEmpty()) Note("Loading apps…")
                }
                items(state.visibleApps, key = { it.packageName }) { app ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .toggleable(app.packageName in state.packages, enabled = editable, role = Role.Checkbox) { viewModel.toggle(app.packageName) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Checkbox(checked = app.packageName in state.packages, onCheckedChange = null, enabled = editable)
                        androidx.compose.foundation.layout.Column {
                            Text(app.label)
                            Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            item {
                Section("Which addresses use the VPN")
                Toggle(
                    "Allow LAN access (printers, casting, local servers)",
                    state.allowLan || policy.allowLan,
                    enabled = editable && !policy.allowLan,
                ) { checked -> viewModel.edit { it.copy(allowLan = checked) } }
                if (policy.allowLan) Note("Your organization allows LAN access for every profile.")
                RouteField(
                    "Only these addresses (empty: what the server sends)",
                    state.includedRoutes,
                    editable,
                ) { value -> viewModel.edit { it.copy(includedRoutes = value) } }
                RouteField("Never these addresses", state.excludedRoutes, editable) { value -> viewModel.edit { it.copy(excludedRoutes = value) } }
                if (policy.excludedRoutes.isNotEmpty()) Note("Your organization also excludes: ${policy.excludedRoutes.joinToString()}")
                Note("One address/prefix per line, for example 192.168.1.0/24 or fd00::/8. Changes apply at the next connection; an active one restarts.")
            }
        }
    }
}

@Composable
private fun Section(title: String) =
    Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 4.dp))

@Composable
private fun Choice(label: String, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(label)
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, modifier = Modifier.weight(1f))
        PathfinderSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun RouteField(label: String, value: String, enabled: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        enabled = enabled,
        minLines = 2,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
}
