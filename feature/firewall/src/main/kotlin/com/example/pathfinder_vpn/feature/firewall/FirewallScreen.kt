package com.example.pathfinder_vpn.feature.firewall

import com.example.pathfinder_vpn.core.designsystem.appString
import androidx.compose.ui.res.stringResource
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.example.pathfinder_vpn.core.designsystem.PathfinderTopBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.pathfinder_vpn.core.model.FirewallRule
import com.example.pathfinder_vpn.core.model.FirewallRule.Action
import com.example.pathfinder_vpn.core.model.FirewallRule.Direction
import com.example.pathfinder_vpn.core.model.FirewallRule.L4
import com.example.pathfinder_vpn.core.model.ProfileSource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FirewallScreen(onBack: () -> Unit, viewModel: FirewallViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val draft by viewModel.draft.collectAsStateWithLifecycle()
    val apps by viewModel.appChoices.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            PathfinderTopBar(
                title = { Text(stringResource(R.string.firewall_firewall)) },
                navigationIcon = { TextButton(onClick = onBack) { Text(stringResource(R.string.firewall_back)) } },
                actions = { TextButton(onClick = { viewModel.edit(null) }) { Text(stringResource(R.string.firewall_add_rule)) } },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
            item {
                Note(
                    stringResource(R.string.firewall_rules_apply_to_traffic_inside_the),
                )
                BlockByDefaultRow(state.blockByDefault, state.blockByDefaultLocked, viewModel::setBlockByDefault)
                HorizontalDivider()
                if (state.rules.isEmpty()) Note(stringResource(R.string.firewall_no_rules_yet))
            }
            items(state.rules, key = { it.source.name + it.id }) { rule ->
                RuleRow(rule, state.apps, onEdit = { viewModel.edit(rule) }, onEnabled = { viewModel.setEnabled(rule, it) })
                HorizontalDivider()
            }
        }
    }
    draft?.let { RuleEditor(it, apps, viewModel::change, viewModel::save, viewModel::cancel, viewModel::delete) }
}

@Composable
private fun BlockByDefaultRow(block: Boolean, locked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        // One focusable switch for TalkBack: the row toggles, the switch only draws.
        Modifier.fillMaxWidth().toggleable(block, enabled = !locked, role = Role.Switch, onValueChange = onChange).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.firewall_block_everything_else), style = MaterialTheme.typography.bodyLarge)
            Text(
                if (block) {
                    stringResource(R.string.firewall_only_traffic_an_allow_rule_matches)
                } else {
                    stringResource(R.string.firewall_off_traffic_no_rule_matches_is)
                },
                style = MaterialTheme.typography.bodySmall,
            )
            if (locked) Text(stringResource(R.string.firewall_set_by_your_organization), style = MaterialTheme.typography.bodySmall)
        }
        PathfinderSwitch(checked = block, onCheckedChange = null, enabled = !locked)
    }
}

@Composable
private fun RuleRow(rule: FirewallRule, apps: Map<String, String>, onEdit: () -> Unit, onEnabled: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = !rule.locked, onClickLabel = stringResource(R.string.firewall_edit_rule), onClick = onEdit)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val summary = rule.summary(apps)
        Column(Modifier.weight(1f)) {
            Text(summary, style = MaterialTheme.typography.bodyLarge)
            val origin = when (rule.source) {
                ProfileSource.MANAGED_CONFIG -> stringResource(R.string.firewall_set_by_your_organization)
                ProfileSource.FILE_IMPORT -> stringResource(R.string.firewall_from_a_provisioning_file)
                ProfileSource.USER -> null
            }
            Text(listOfNotNull(origin, stringResource(R.string.firewall_priority, rule.priority)).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        }
        // Its own action (the row edits), so it needs its own name for TalkBack.
        val switchLabel = stringResource(R.string.firewall_rule_enabled, summary)
        PathfinderSwitch(
            checked = rule.enabled,
            onCheckedChange = if (rule.locked) null else onEnabled,
            enabled = !rule.locked,
            modifier = Modifier.semantics { contentDescription = switchLabel },
        )
    }
}

private fun FirewallRule.summary(apps: Map<String, String>): String = buildString {
    append(if (action == Action.BLOCK) appString(R.string.firewall_block) else appString(R.string.firewall_allow))
    append(if (direction == Direction.INBOUND) appString(R.string.firewall_incoming_2) else "")
    append(" ")
    append(appPackage?.let { apps[it] ?: it } ?: appString(R.string.firewall_all_apps_2))
    if (protocol != L4.ANY) append(", ${protocol.name}")
    append(destination?.let { if (direction == Direction.INBOUND) appString(R.string.firewall_from, it) else appString(R.string.firewall_to, it) } ?: "")
    ports?.let { append(appString(R.string.firewall_port, it)) }
}

@Composable
private fun RuleEditor(
    draft: RuleDraft,
    apps: List<AppChoice>,
    onChange: ((RuleDraft) -> RuleDraft) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    onDelete: (String) -> Unit,
) {
    var pickingApp by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(if (draft.id == null) stringResource(R.string.firewall_new_rule) else stringResource(R.string.firewall_edit_rule)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ChoiceRow(listOf(Action.BLOCK to stringResource(R.string.firewall_block), Action.ALLOW to stringResource(R.string.firewall_allow)), draft.action) { a -> onChange { it.copy(action = a) } }
                ChoiceRow(listOf(Direction.OUTBOUND to stringResource(R.string.firewall_outgoing), Direction.INBOUND to stringResource(R.string.firewall_incoming)), draft.direction) { d -> onChange { it.copy(direction = d) } }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        apps.firstOrNull { it.packageName == draft.appPackage }?.label ?: draft.appPackage.ifEmpty { stringResource(R.string.firewall_all_apps) },
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { pickingApp = true }) { Text(stringResource(R.string.firewall_choose_app)) }
                }
                ChoiceRow(listOf(L4.ANY to stringResource(R.string.firewall_any), L4.TCP to "TCP", L4.UDP to "UDP", L4.ICMP to "ICMP"), draft.protocol) { p -> onChange { it.copy(protocol = p) } }
                Field(stringResource(R.string.firewall_address_network_or_host_name_empty), draft.destination) { v -> onChange { it.copy(destination = v) } }
                if (draft.protocol != L4.ICMP) Field(stringResource(R.string.firewall_ports_e_g_443_or_8000), draft.ports) { v -> onChange { it.copy(ports = v) } }
                Field(stringResource(R.string.firewall_priority_lower_first), draft.priority, KeyboardType.Number) { v -> onChange { it.copy(priority = v) } }
                draft.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = onSave) { Text(stringResource(R.string.firewall_save)) } },
        dismissButton = {
            Row {
                draft.id?.let { id -> TextButton(onClick = { onDelete(id) }) { Text(stringResource(R.string.firewall_delete)) } }
                TextButton(onClick = onCancel) { Text(stringResource(R.string.firewall_cancel)) }
            }
        },
    )
    if (pickingApp) {
        AppPicker(apps, onPick = { pkg -> onChange { it.copy(appPackage = pkg) }; pickingApp = false }, onDismiss = { pickingApp = false })
    }
}

@Composable
private fun AppPicker(apps: List<AppChoice>, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.firewall_choose_app)) },
        text = {
            Column {
                OutlinedTextField(query, { query = it }, label = { Text(stringResource(R.string.firewall_search)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    item { Text(stringResource(R.string.firewall_all_apps), Modifier.fillMaxWidth().clickable { onPick("") }.padding(vertical = 10.dp)) }
                    items(apps.filter { query.isBlank() || it.label.contains(query, true) || it.packageName.contains(query, true) }, key = { it.packageName }) { app ->
                        Column(Modifier.fillMaxWidth().clickable { onPick(app.packageName) }.padding(vertical = 8.dp)) {
                            Text(app.label)
                            Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.firewall_cancel)) } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ChoiceRow(choices: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    FlowRow(Modifier.fillMaxWidth()) {
        choices.forEach { (value, label) ->
            Row(
                // 48 dp tall: the rows were 32-44 dp, under the minimum touch target.
                Modifier.heightIn(min = 48.dp).selectable(value == selected, role = Role.RadioButton) { onSelect(value) }.padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = value == selected, onClick = null)
                Text(label, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun Field(label: String, value: String, keyboard: KeyboardType = KeyboardType.Ascii, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = keyboard),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
}

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
