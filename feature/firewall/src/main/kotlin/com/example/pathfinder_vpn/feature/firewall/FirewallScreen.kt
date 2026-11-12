package com.example.pathfinder_vpn.feature.firewall

import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.clickable
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.Arrangement
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.Column
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.FlowRow
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.Row
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.fillMaxSize
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.fillMaxWidth
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.heightIn
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.padding
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.lazy.LazyColumn
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.lazy.items
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.rememberScrollState
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.selection.selectable
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.text.KeyboardOptions
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.verticalScroll
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.AlertDialog
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.ExperimentalMaterial3Api
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.getValue
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.runtime.mutableStateOf
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.runtime.remember
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.runtime.setValue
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
import com.example.pathfinder_vpn.core.model.FirewallRule
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.model.FirewallRule.Action
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.model.FirewallRule.Direction
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.model.FirewallRule.L4
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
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
                title = { Text("Firewall") },
                navigationIcon = { TextButton(onClick = onBack) { Text("Back") } },
                actions = { TextButton(onClick = { viewModel.edit(null) }) { Text("Add rule") } },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
            item {
                Note(
                    "Rules apply to traffic inside the VPN while it is connected, and take effect at once. " +
                        "The first matching rule decides; traffic no rule matches is allowed. " +
                        "Host names match the addresses DNS answered for them, including subdomains.",
                )
                if (state.rules.isEmpty()) Note("No rules yet.")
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
private fun RuleRow(rule: FirewallRule, apps: Map<String, String>, onEdit: () -> Unit, onEnabled: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = !rule.locked, onClick = onEdit).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(rule.summary(apps), style = MaterialTheme.typography.bodyLarge)
            val origin = when (rule.source) {
                ProfileSource.MANAGED_CONFIG -> "Set by your organization"
                ProfileSource.FILE_IMPORT -> "From a provisioning file"
                ProfileSource.USER -> null
            }
            Text(listOfNotNull(origin, "priority ${rule.priority}").joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        }
        PathfinderSwitch(checked = rule.enabled, onCheckedChange = if (rule.locked) null else onEnabled, enabled = !rule.locked)
    }
}

private fun FirewallRule.summary(apps: Map<String, String>): String = buildString {
    append(if (action == Action.BLOCK) "Block" else "Allow")
    append(if (direction == Direction.INBOUND) " incoming" else "")
    append(" ")
    append(appPackage?.let { apps[it] ?: it } ?: "all apps")
    if (protocol != L4.ANY) append(", ${protocol.name}")
    append(destination?.let { if (direction == Direction.INBOUND) ", from $it" else ", to $it" } ?: "")
    ports?.let { append(", port $it") }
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
        title = { Text(if (draft.id == null) "New rule" else "Edit rule") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ChoiceRow(listOf(Action.BLOCK to "Block", Action.ALLOW to "Allow"), draft.action) { a -> onChange { it.copy(action = a) } }
                ChoiceRow(listOf(Direction.OUTBOUND to "Outgoing", Direction.INBOUND to "Incoming"), draft.direction) { d -> onChange { it.copy(direction = d) } }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        apps.firstOrNull { it.packageName == draft.appPackage }?.label ?: draft.appPackage.ifEmpty { "All apps" },
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { pickingApp = true }) { Text("Choose app") }
                }
                ChoiceRow(listOf(L4.ANY to "Any", L4.TCP to "TCP", L4.UDP to "UDP", L4.ICMP to "ICMP"), draft.protocol) { p -> onChange { it.copy(protocol = p) } }
                Field("Address, network or host name (empty: anywhere)", draft.destination) { v -> onChange { it.copy(destination = v) } }
                if (draft.protocol != L4.ICMP) Field("Ports, e.g. 443 or 8000-8100 (empty: any)", draft.ports) { v -> onChange { it.copy(ports = v) } }
                Field("Priority (lower first)", draft.priority, KeyboardType.Number) { v -> onChange { it.copy(priority = v) } }
                draft.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = onSave) { Text("Save") } },
        dismissButton = {
            Row {
                draft.id?.let { id -> TextButton(onClick = { onDelete(id) }) { Text("Delete") } }
                TextButton(onClick = onCancel) { Text("Cancel") }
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
        title = { Text("Choose app") },
        text = {
            Column {
                OutlinedTextField(query, { query = it }, label = { Text("Search") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    item { Text("All apps", Modifier.fillMaxWidth().clickable { onPick("") }.padding(vertical = 10.dp)) }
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
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ChoiceRow(choices: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    FlowRow(Modifier.fillMaxWidth()) {
        choices.forEach { (value, label) ->
            Row(
                Modifier.selectable(value == selected, role = Role.RadioButton) { onSelect(value) }.padding(end = 8.dp, top = 4.dp, bottom = 4.dp),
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
