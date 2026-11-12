package com.example.pathfinder_vpn.feature.adblock

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.example.pathfinder_vpn.core.designsystem.PathfinderTopBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.pathfinder_vpn.core.model.DnsFilterMode
import com.example.pathfinder_vpn.core.model.DnsFilterSettings.Mode
import java.text.DateFormat
import java.util.Date

/** Design section 7.3: a filtering resolver (Mode A) or local blocklists (Mode B), plus allow and deny lists. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AdBlockScreen(onBack: () -> Unit, viewModel: AdBlockViewModel = hiltViewModel()) {
    val form by viewModel.form.collectAsStateWithLifecycle()
    val policy by viewModel.policy.collectAsStateWithLifecycle()
    val effective by viewModel.effective.collectAsStateWithLifecycle()
    val lists by viewModel.lists.collectAsStateWithLifecycle()
    val updating by viewModel.updating.collectAsStateWithLifecycle()
    val blocked by viewModel.blockedDomains.collectAsStateWithLifecycle()
    val modeLocked = policy.dnsFilterMode != null
    val upstreamLocked = policy.dnsFilterUpstream.isNotEmpty()
    val listsLocked = policy.dnsBlocklistUrls.isNotEmpty()

    Scaffold(
        topBar = {
            PathfinderTopBar(
                title = { Text("Ad blocking") },
                navigationIcon = { TextButton(onClick = onBack) { Text("Back") } },
                actions = { TextButton(onClick = viewModel::save) { Text("Save") } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            form.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 8.dp)) }
            if (form.saved) Note("Saved. A connected VPN applies it now (a new DNS server reconnects it).")
            if (modeLocked) {
                Note(
                    when (policy.dnsFilterMode) {
                        DnsFilterMode.OFF -> "Your organization turned ad blocking off."
                        DnsFilterMode.UPSTREAM -> "Your organization turned on a filtering DNS."
                        else -> "Your organization turned on local blocklists."
                    },
                )
            }
            Toggle("Block ads and trackers", if (modeLocked) effective.enabled else form.enabled, enabled = !modeLocked) { on ->
                viewModel.change { it.copy(enabled = on) }
            }
            val mode = if (modeLocked) effective.mode else form.mode
            Choice("Filtering DNS: a resolver that refuses ad domains", mode == Mode.UPSTREAM_FILTERING_DNS, !modeLocked) {
                viewModel.change { it.copy(mode = Mode.UPSTREAM_FILTERING_DNS) }
            }
            Choice("Local blocklists: this device blocks the listed domains", mode == Mode.LOCAL_BLOCKLIST, !modeLocked) {
                viewModel.change { it.copy(mode = Mode.LOCAL_BLOCKLIST) }
            }

            if (mode == Mode.UPSTREAM_FILTERING_DNS) {
                Section("Filtering DNS")
                if (upstreamLocked) {
                    Note("Set by your organization: ${policy.dnsFilterUpstream.joinToString()}")
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdBlockViewModel.RESOLVERS.forEach { preset ->
                            AssistChip(onClick = { viewModel.change { it.copy(upstream = preset.values.joinToString("\n")) } }, label = { Text(preset.label) })
                        }
                    }
                    Lines("IP addresses, or one https:// DNS-over-HTTPS URL", form.upstream) { v -> viewModel.change { it.copy(upstream = v) } }
                    Note("Addresses replace the profile's DNS servers. A DNS-over-HTTPS URL is reached through the VPN by this app.")
                }
            } else {
                Section("Blocklists")
                if (listsLocked) {
                    Note("Set by your organization: ${policy.dnsBlocklistUrls.joinToString()}")
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdBlockViewModel.LISTS.forEach { preset ->
                            AssistChip(
                                onClick = {
                                    viewModel.change { form ->
                                        val current = form.blocklistUrls.lines().map(String::trim).filter(String::isNotEmpty)
                                        form.copy(blocklistUrls = (current + preset.values).distinct().joinToString("\n"))
                                    }
                                },
                                label = { Text(preset.label) },
                            )
                        }
                    }
                    Lines("https:// URLs of hosts files or domain lists", form.blocklistUrls) { v -> viewModel.change { it.copy(blocklistUrls = v) } }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (updating) "Updating…" else "$blocked domains blocked", modifier = Modifier.weight(1f))
                    TextButton(onClick = viewModel::updateLists, enabled = !updating) { Text("Update now") }
                }
                lists.forEach { list ->
                    Text(list.url, style = MaterialTheme.typography.bodySmall)
                    Text(
                        listOfNotNull(
                            "${list.domains} domains",
                            list.updatedAt?.let { "updated " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it)) },
                            list.error?.let { "last update failed: $it" },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (list.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                }
                Note("Lists download over the network now and then once a day. Save first to download new ones.")
            }

            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            Section("Always block")
            Lines("Domains, one per line (subdomains too)", form.denylist) { v -> viewModel.change { it.copy(denylist = v) } }
            Section("Never block")
            Lines("Domains, one per line (subdomains too)", form.allowlist) { v -> viewModel.change { it.copy(allowlist = v) } }
            Note(
                "Blocked names get the address 0.0.0.0, so apps fail at once. Private DNS (DNS over TLS) is blocked " +
                    "while filtering so that Android uses the VPN's DNS. Filtering applies while the VPN is connected.",
            )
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
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun Lines(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        minLines = 2,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
}
