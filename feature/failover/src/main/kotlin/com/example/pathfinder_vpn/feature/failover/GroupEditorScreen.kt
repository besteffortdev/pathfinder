package com.example.pathfinder_vpn.feature.failover

import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.background
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.Arrangement
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.Column
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.rememberScrollState
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.selection.selectable
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.selection.toggleable
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.text.KeyboardOptions
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.draw.clip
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
import com.example.pathfinder_vpn.core.designsystem.PathfinderTopBar
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.model.RuntimeFailureAction

/**
 * Create or edit a failover group. One card per stage, in the order they happen: which profiles,
 * how to check one, connecting, staying connected, returning to a higher profile.
 */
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
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (state.locked) Note("Set by your organization.")
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            OutlinedTextField(
                value = state.name,
                onValueChange = { value -> viewModel.edit { it.copy(name = value) } },
                label = { Text("Group name") },
                singleLine = true,
                enabled = editable,
                modifier = Modifier.fillMaxWidth(),
            )

            Stage(1, "Profiles", "Tried from the top. The first one that connects is used.") {
                if (state.members.isEmpty()) Note("No profiles yet: add some below.")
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
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    Note("Add a profile:")
                    state.candidates.forEach { profile ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(profile.name, modifier = Modifier.weight(1f))
                            TextButton(onClick = { viewModel.add(profile.id) }) { Text("Add") }
                        }
                    }
                }
            }

            Stage(2, "Health check", "How the app tells that a profile works. It runs when connecting and again while connected.") {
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
                Choice("An address answers a ping through the VPN", state.check == CheckType.PING, editable) {
                    viewModel.edit { it.copy(check = CheckType.PING) }
                }
                if (state.check == CheckType.PING) {
                    Field("Address or name, e.g. 192.168.1.1", state.pingHost, editable) { v -> viewModel.edit { it.copy(pingHost = v) } }
                }
            }

            Stage(3, "Connecting", "Each profile gets this long to connect and pass the health check once. If it doesn't, the next profile is tried.") {
                Field("Seconds per attempt", state.connectTimeout, editable, KeyboardType.Number) { v -> viewModel.edit { it.copy(connectTimeout = v) } }
            }

            Stage(4, "While connected", "The health check repeats to catch a server that stops working.") {
                Field("Seconds between checks", state.checkInterval, editable, KeyboardType.Number) { v -> viewModel.edit { it.copy(checkInterval = v) } }
                Field("Failed checks before switching", state.failuresBeforeLost, editable, KeyboardType.Number) { v ->
                    viewModel.edit { it.copy(failuresBeforeLost = v) }
                }
                detectionTime(state.checkInterval, state.failuresBeforeLost)?.let { Note(it) }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text("Then", style = MaterialTheme.typography.titleSmall)
                listOf(
                    RuntimeFailureAction.NEXT to "Try the next profile",
                    RuntimeFailureAction.RETRY_SAME to "Reconnect the same profile first",
                    RuntimeFailureAction.STOP to "Stop",
                ).forEach { (action, label) ->
                    Choice(label, state.onRuntimeFailure == action, editable) { viewModel.edit { it.copy(onRuntimeFailure = action) } }
                }
            }

            Stage(5, "Returning to a higher profile", "When a lower profile is in use because a higher one failed.") {
                Row(
                    Modifier.fillMaxWidth()
                        .toggleable(state.failBack, enabled = editable, role = Role.Switch) { v -> viewModel.edit { it.copy(failBack = v) } }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Return to a higher profile")
                        Note("Every 5 minutes, try the profiles above the current one. Traffic pauses briefly.")
                    }
                    PathfinderSwitch(checked = state.failBack, onCheckedChange = null, enabled = editable)
                }
            }
        }
    }
}

/**
 * "A server that goes down is noticed after about 5 to 30 seconds." The monitor waits the
 * interval after each check, and a failing check itself takes up to 10 s.
 */
private fun detectionTime(interval: String, failures: String): String? {
    val every = interval.toIntOrNull()?.takeIf { it in 5..3_600 } ?: return null
    val count = failures.toIntOrNull()?.takeIf { it in 1..10 } ?: return null
    val least = every * (count - 1) + 1
    val most = (every + 10) * count
    return "A server that goes down is noticed after about ${seconds(least)} to ${seconds(most)}."
}

private fun seconds(s: Int) = if (s < 120) "$s seconds" else "${s / 60} minutes"

/** One stage of the group's behaviour, set apart as a card. */
@Composable
private fun Stage(number: Int, title: String, description: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // Amber stays for the main action (style guide); the cards themselves set the stages apart.
        Text("$number · $title", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Text(
            description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        content()
    }
}

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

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
