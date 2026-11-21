package com.example.pathfinder_vpn.feature.splittunnel

import androidx.compose.ui.res.stringResource
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.heightIn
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
                title = { Text(state.profile?.name ?: stringResource(R.string.split_split_tunneling)) },
                navigationIcon = { TextButton(onClick = onDone) { Text(stringResource(R.string.split_back)) } },
                actions = { if (editable) TextButton(onClick = viewModel::save) { Text(stringResource(R.string.split_save)) } },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding().padding(horizontal = 16.dp)) {
            item {
                if (state.readOnly) Note(stringResource(R.string.split_set_by_your_organization_with_the))
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Section(stringResource(R.string.split_which_apps_use_the_vpn))
                if (appsManaged) Note(stringResource(R.string.split_your_organization_decides_this_for_every))
                listOf(
                    AppMode.ALL to stringResource(R.string.split_all_apps),
                    AppMode.INCLUDE_ONLY to stringResource(R.string.split_only_the_selected_apps),
                    AppMode.EXCLUDE to stringResource(R.string.split_all_apps_except_the_selected_ones),
                ).forEach { (mode, label) ->
                    Choice(label, state.appMode == mode, editable && !appsManaged) { viewModel.edit { it.copy(appMode = mode) } }
                }
            }
            if (state.appMode != AppMode.ALL && !appsManaged) {
                item {
                    OutlinedTextField(
                        value = state.query,
                        onValueChange = viewModel::setQuery,
                        label = { Text(stringResource(R.string.split_search_apps)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Toggle(stringResource(R.string.split_show_system_apps), state.showSystem, enabled = true, onChange = viewModel::setShowSystem)
                    if (state.apps.isEmpty()) Note(stringResource(R.string.split_loading_apps))
                }
                items(state.visibleApps, key = { it.packageName }) { app ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp).toggleable(app.packageName in state.packages, enabled = editable, role = Role.Checkbox) { viewModel.toggle(app.packageName) }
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
                Section(stringResource(R.string.split_which_addresses_use_the_vpn))
                Toggle(
                    stringResource(R.string.split_allow_lan_access_printers_casting_local),
                    state.allowLan || policy.allowLan,
                    enabled = editable && !policy.allowLan,
                ) { checked -> viewModel.edit { it.copy(allowLan = checked) } }
                if (policy.allowLan) Note(stringResource(R.string.split_your_organization_allows_lan_access_for))
                RouteField(
                    stringResource(R.string.split_only_these_addresses_empty_what_the),
                    state.includedRoutes,
                    editable,
                ) { value -> viewModel.edit { it.copy(includedRoutes = value) } }
                RouteField(stringResource(R.string.split_never_these_addresses), state.excludedRoutes, editable) { value -> viewModel.edit { it.copy(excludedRoutes = value) } }
                if (policy.excludedRoutes.isNotEmpty()) Note(stringResource(R.string.split_your_organization_also_excludes, policy.excludedRoutes.joinToString()))
                Note(stringResource(R.string.split_one_address_prefix_per_line_for))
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
        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect).padding(vertical = 8.dp),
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
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange).padding(vertical = 8.dp),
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
