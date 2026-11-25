package com.pathfinder.vpn.feature.wizard

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.pathfinder.vpn.core.designsystem.PathfinderIcons

/** Account number, then countries ▸ cities ▸ servers to tick; each ticked server becomes a profile. */
@Composable
internal fun MullvadStep(
    picker: MullvadPicker,
    error: String?,
    onChange: ((MullvadPicker) -> MullvadPicker) -> Unit,
    onRetry: () -> Unit,
    onImport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Hundreds of servers: a lazy list, so not inside the wizard's scrolling column.
    val rows = remember(picker.countries, picker.query, picker.selected, picker.expanded) { picker.rows() }
    val searching = picker.query.isNotBlank()
    Column(modifier.fillMaxSize().imePadding()) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item(key = "intro") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Text(stringResource(R.string.wizard_mullvad_intro))
                    Field(
                        stringResource(R.string.wizard_mullvad_account_number),
                        picker.account,
                        { v -> onChange { it.copy(account = v) } },
                        KeyboardType.NumberPassword,
                        secret = true,
                    )
                }
            }
            when {
                picker.loading -> item(key = "loading") {
                    Row(
                        modifier = Modifier.padding(vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(24.dp))
                        Text(stringResource(R.string.wizard_mullvad_loading))
                    }
                }
                picker.loadError != null -> item(key = "failed") {
                    Column(Modifier.padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(picker.loadError, color = MaterialTheme.colorScheme.error)
                        OutlinedButton(onClick = onRetry) { Text(stringResource(R.string.wizard_mullvad_retry)) }
                    }
                }
                else -> {
                    item(key = "search") {
                        OutlinedTextField(
                            value = picker.query,
                            onValueChange = { v -> onChange { it.copy(query = v) } },
                            label = { Text(stringResource(R.string.wizard_mullvad_search)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp),
                        )
                    }
                    if (rows.isEmpty()) item(key = "none") { Text(stringResource(R.string.wizard_mullvad_no_match)) }
                    items(rows, key = { row ->
                        when (row) {
                            is MullvadPicker.Row.Country -> "c:${row.key}"
                            is MullvadPicker.Row.City -> "t:${row.key}"
                            is MullvadPicker.Row.Relay -> "r:${row.key}"
                        }
                    }) { row ->
                        when (row) {
                            is MullvadPicker.Row.Country -> GroupRow(
                                level = 0,
                                label = row.country.name,
                                chosen = row.chosen,
                                total = row.country.relays.size,
                                selection = row.selection,
                                expanded = row.expanded,
                                onToggle = { onChange { it.toggle(row.country.relays) } },
                                onExpand = if (searching) null else ({ onChange { it.toggleExpanded(row.key) } }),
                            )
                            is MullvadPicker.Row.City -> GroupRow(
                                level = 1,
                                label = row.city.name,
                                chosen = row.chosen,
                                total = row.city.relays.size,
                                selection = row.selection,
                                expanded = row.expanded,
                                onToggle = { onChange { it.toggle(row.city.relays) } },
                                onExpand = if (searching) null else ({ onChange { it.toggleExpanded(row.key) } }),
                            )
                            is MullvadPicker.Row.Relay -> Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .toggleable(row.selected, role = Role.Checkbox) { onChange { it.toggle(listOf(row.relay)) } }
                                    .padding(start = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = row.selected, onCheckedChange = null, modifier = Modifier.padding(12.dp))
                                Text(row.relay.hostname, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextButton(
                onClick = { onChange { it.copy(selected = emptySet()) } },
                enabled = picker.selected.isNotEmpty() && !picker.importing,
            ) { Text(stringResource(R.string.wizard_mullvad_clear)) }
            Button(
                onClick = onImport,
                enabled = picker.selected.isNotEmpty() && !picker.importing,
                modifier = Modifier.weight(1f),
            ) {
                if (picker.importing) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Text(stringResource(R.string.wizard_mullvad_import, picker.selected.size))
                }
            }
        }
    }
}

/** A country or city: the box ticks all its servers, the rest of the row opens it. */
@Composable
private fun GroupRow(
    level: Int,
    label: String,
    chosen: Int,
    total: Int,
    selection: Selection,
    expanded: Boolean,
    onToggle: () -> Unit,
    onExpand: (() -> Unit)?,
) {
    val count = if (chosen == 0) pluralStringResource(R.plurals.wizard_mullvad_servers, total, total) else stringResource(R.string.wizard_mullvad_count, chosen, total)
    val expandedText = stringResource(if (expanded) R.string.wizard_mullvad_expanded else R.string.wizard_mullvad_collapsed)
    val selectLabel = stringResource(R.string.wizard_mullvad_select, label)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .then(
                if (onExpand != null) {
                    Modifier.clickable(onClick = onExpand).semantics { stateDescription = expandedText }
                } else {
                    Modifier.clickable(onClick = onToggle)
                },
            )
            .padding(start = (level * 24).dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TriStateCheckbox(
            state = when (selection) {
                Selection.NONE -> ToggleableState.Off
                Selection.SOME -> ToggleableState.Indeterminate
                Selection.ALL -> ToggleableState.On
            },
            onClick = onToggle,
            modifier = Modifier.semantics { contentDescription = selectLabel },
        )
        Text(
            label,
            style = if (level == 0) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        Text(count, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (onExpand != null) {
            Icon(
                PathfinderIcons.ExpandMore,
                contentDescription = null,
                modifier = Modifier.padding(horizontal = 12.dp).rotate(if (expanded) 180f else 0f),
            )
        }
    }
}
