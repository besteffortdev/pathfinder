package com.example.pathfinder_vpn.feature.failover

import com.example.pathfinder_vpn.core.designsystem.appString
import androidx.compose.ui.res.stringResource
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.background
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.heightIn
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
import com.example.pathfinder_vpn.core.model.MemberOrder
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
                title = { Text(if (state.isNew) stringResource(R.string.failover_new_failover_group) else state.name.ifBlank { stringResource(R.string.failover_failover_group) }) },
                navigationIcon = { TextButton(onClick = onDone) { Text(stringResource(R.string.failover_back)) } },
                actions = { if (editable && state.loaded) TextButton(onClick = viewModel::save) { Text(stringResource(R.string.failover_save)) } },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (state.locked) Note(stringResource(R.string.failover_set_by_your_organization))
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            OutlinedTextField(
                value = state.name,
                onValueChange = { value -> viewModel.edit { it.copy(name = value) } },
                label = { Text(stringResource(R.string.failover_group_name)) },
                singleLine = true,
                enabled = editable,
                modifier = Modifier.fillMaxWidth(),
            )

            val fastest = state.order == MemberOrder.FASTEST
            Stage(
                1, stringResource(R.string.failover_profiles),
                stringResource(if (fastest) R.string.failover_order_fastest_help else R.string.failover_tried_from_the_top_the_first),
            ) {
                Choice(stringResource(R.string.failover_order_priority), !fastest, editable) { viewModel.edit { it.copy(order = MemberOrder.PRIORITY) } }
                Choice(stringResource(R.string.failover_order_fastest), fastest, editable) { viewModel.edit { it.copy(order = MemberOrder.FASTEST) } }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                if (state.members.isEmpty()) Note(stringResource(R.string.failover_no_profiles_yet_add_some_below))
                state.members.forEachIndexed { index, id ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${index + 1}. ${state.name(id)}", modifier = Modifier.weight(1f))
                        if (editable) {
                            TextButton(onClick = { viewModel.move(id, -1) }, enabled = index > 0) { Text("Up") }
                            TextButton(onClick = { viewModel.move(id, 1) }, enabled = index < state.members.lastIndex) { Text(stringResource(R.string.failover_down)) }
                            TextButton(onClick = { viewModel.remove(id) }) { Text(stringResource(R.string.failover_remove)) }
                        }
                    }
                }
                if (editable && state.candidates.isNotEmpty()) {
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    Note(stringResource(R.string.failover_add_a_profile))
                    state.candidates.forEach { profile ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(profile.name, modifier = Modifier.weight(1f))
                            TextButton(onClick = { viewModel.add(profile.id) }) { Text(stringResource(R.string.failover_add)) }
                        }
                    }
                }
            }

            Stage(2, stringResource(R.string.failover_health_check), stringResource(R.string.failover_how_the_app_tells_that_a)) {
                Choice(stringResource(R.string.failover_the_server_answers_wireguard_handshake), state.check == CheckType.HANDSHAKE, editable) {
                    viewModel.edit { it.copy(check = CheckType.HANDSHAKE) }
                }
                Choice(stringResource(R.string.failover_a_web_address_answers_through_the), state.check == CheckType.HTTP, editable) {
                    viewModel.edit { it.copy(check = CheckType.HTTP) }
                }
                if (state.check == CheckType.HTTP) {
                    Field(stringResource(R.string.failover_address_e_g_https_intranet_example), state.url, editable) { v -> viewModel.edit { it.copy(url = v) } }
                    Note(stringResource(R.string.failover_it_must_answer_204_no_content))
                }
                Choice(stringResource(R.string.failover_a_name_resolves_through_the_vpn), state.check == CheckType.DNS, editable) {
                    viewModel.edit { it.copy(check = CheckType.DNS) }
                }
                if (state.check == CheckType.DNS) {
                    Field(stringResource(R.string.failover_name_e_g_intranet_example_com), state.hostname, editable) { v -> viewModel.edit { it.copy(hostname = v) } }
                }
                Choice(stringResource(R.string.failover_an_address_answers_a_ping_through), state.check == CheckType.PING, editable) {
                    viewModel.edit { it.copy(check = CheckType.PING) }
                }
                if (state.check == CheckType.PING) {
                    Field(stringResource(R.string.failover_address_or_name_e_g_192), state.pingHost, editable) { v -> viewModel.edit { it.copy(pingHost = v) } }
                }
            }

            Stage(3, stringResource(R.string.failover_connecting), stringResource(R.string.failover_each_profile_gets_this_long_to)) {
                Field(stringResource(R.string.failover_seconds_per_attempt), state.connectTimeout, editable, KeyboardType.Number) { v -> viewModel.edit { it.copy(connectTimeout = v) } }
            }

            Stage(4, stringResource(R.string.failover_while_connected), stringResource(R.string.failover_the_health_check_repeats_to_catch)) {
                Field(stringResource(R.string.failover_seconds_between_checks), state.checkInterval, editable, KeyboardType.Number) { v -> viewModel.edit { it.copy(checkInterval = v) } }
                Field(stringResource(R.string.failover_failed_checks_before_switching), state.failuresBeforeLost, editable, KeyboardType.Number) { v ->
                    viewModel.edit { it.copy(failuresBeforeLost = v) }
                }
                detectionTime(state.checkInterval, state.failuresBeforeLost)?.let { Note(it) }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text(stringResource(R.string.failover_then), style = MaterialTheme.typography.titleSmall)
                listOf(
                    RuntimeFailureAction.NEXT to stringResource(R.string.failover_try_the_next_profile),
                    RuntimeFailureAction.RETRY_SAME to stringResource(R.string.failover_reconnect_the_same_profile_first),
                    RuntimeFailureAction.STOP to stringResource(R.string.failover_stop),
                ).forEach { (action, label) ->
                    Choice(label, state.onRuntimeFailure == action, editable) { viewModel.edit { it.copy(onRuntimeFailure = action) } }
                }
            }

            Stage(
                5,
                stringResource(if (fastest) R.string.failover_moving_to_a_faster_server else R.string.failover_returning_to_a_higher_profile),
                stringResource(if (fastest) R.string.failover_moving_help else R.string.failover_when_a_lower_profile_is_in),
            ) {
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 48.dp).toggleable(state.failBack, enabled = editable, role = Role.Switch) { v -> viewModel.edit { it.copy(failBack = v) } }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(if (fastest) R.string.failover_move_to_a_faster_server else R.string.failover_return_to_a_higher_profile))
                        Note(stringResource(if (fastest) R.string.failover_every_5_minutes_time_the_servers else R.string.failover_every_5_minutes_try_the_profiles))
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
    return appString(R.string.failover_a_server_that_goes_down_is, seconds(least), seconds(most))
}

private fun seconds(s: Int) = if (s < 120) appString(R.string.failover_seconds, s) else appString(R.string.failover_minutes, s / 60)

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
        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect).padding(vertical = 6.dp),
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
