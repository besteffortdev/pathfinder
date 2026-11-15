package com.example.pathfinder_vpn.feature.adblock

import androidx.compose.ui.res.stringResource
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
import androidx.compose.material3.AssistChip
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
import com.example.pathfinder_vpn.core.model.DnsFilterMode
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.model.DnsFilterSettings.Mode
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import java.text.DateFormat
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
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
                title = { Text(stringResource(R.string.adblock_ad_blocking)) },
                navigationIcon = { TextButton(onClick = onBack) { Text(stringResource(R.string.adblock_back)) } },
                actions = { TextButton(onClick = viewModel::save) { Text(stringResource(R.string.adblock_save)) } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            form.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 8.dp)) }
            if (form.saved) Note(stringResource(R.string.adblock_saved_a_connected_vpn_applies_it))
            if (modeLocked) {
                Note(
                    when (policy.dnsFilterMode) {
                        DnsFilterMode.OFF -> stringResource(R.string.adblock_your_organization_turned_ad_blocking_off)
                        DnsFilterMode.UPSTREAM -> stringResource(R.string.adblock_your_organization_turned_on_a_filtering)
                        else -> stringResource(R.string.adblock_your_organization_turned_on_local_blocklists)
                    },
                )
            }
            Toggle(stringResource(R.string.adblock_block_ads_and_trackers), if (modeLocked) effective.enabled else form.enabled, enabled = !modeLocked) { on ->
                viewModel.change { it.copy(enabled = on) }
            }
            val mode = if (modeLocked) effective.mode else form.mode
            Choice(stringResource(R.string.adblock_filtering_dns_a_resolver_that_refuses), mode == Mode.UPSTREAM_FILTERING_DNS, !modeLocked) {
                viewModel.change { it.copy(mode = Mode.UPSTREAM_FILTERING_DNS) }
            }
            Choice(stringResource(R.string.adblock_local_blocklists_this_device_blocks_the), mode == Mode.LOCAL_BLOCKLIST, !modeLocked) {
                viewModel.change { it.copy(mode = Mode.LOCAL_BLOCKLIST) }
            }

            if (mode == Mode.UPSTREAM_FILTERING_DNS) {
                Section(stringResource(R.string.adblock_filtering_dns))
                if (upstreamLocked) {
                    Note(stringResource(R.string.adblock_set_by_your_organization_2, policy.dnsFilterUpstream.joinToString()))
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdBlockViewModel.RESOLVERS.forEach { preset ->
                            AssistChip(onClick = { viewModel.change { it.copy(upstream = preset.values.joinToString("\n")) } }, label = { Text(preset.label) })
                        }
                    }
                    Lines(stringResource(R.string.adblock_ip_addresses_or_one_https_dns), form.upstream) { v -> viewModel.change { it.copy(upstream = v) } }
                    Note(stringResource(R.string.adblock_addresses_replace_the_profile_s_dns))
                }
            } else {
                Section(stringResource(R.string.adblock_blocklists))
                if (listsLocked) {
                    Note(stringResource(R.string.adblock_set_by_your_organization_2, policy.dnsBlocklistUrls.joinToString()))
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
                    Lines(stringResource(R.string.adblock_https_urls_of_hosts_files_or), form.blocklistUrls) { v -> viewModel.change { it.copy(blocklistUrls = v) } }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (updating) stringResource(R.string.adblock_updating) else stringResource(R.string.adblock_domains_blocked, blocked), modifier = Modifier.weight(1f))
                    TextButton(onClick = viewModel::updateLists, enabled = !updating) { Text(stringResource(R.string.adblock_update_now)) }
                }
                lists.forEach { list ->
                    Text(list.url, style = MaterialTheme.typography.bodySmall)
                    Text(
                        listOfNotNull(
                            stringResource(R.string.adblock_domains, list.domains),
                            list.updatedAt?.let { stringResource(R.string.adblock_updated) + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it)) },
                            list.error?.let { stringResource(R.string.adblock_last_update_failed, it) },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (list.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                }
                Note(stringResource(R.string.adblock_lists_download_over_the_network_now))
            }

            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            val dohLocked = policy.dnsBlockDoh != null
            Toggle(stringResource(R.string.adblock_block_dns_over_https_servers), if (dohLocked) effective.blockDoh else form.blockDoh, enabled = !dohLocked) { on ->
                viewModel.change { it.copy(blockDoh = on) }
            }
            Note(
                (if (dohLocked) stringResource(R.string.adblock_set_by_your_organization) else "") +
                    stringResource(R.string.adblock_browsers_and_apps_with_their_own),
            )
            Section(stringResource(R.string.adblock_always_block))
            Lines(stringResource(R.string.adblock_domains_one_per_line_subdomains_too), form.denylist) { v -> viewModel.change { it.copy(denylist = v) } }
            Section(stringResource(R.string.adblock_never_block))
            Lines(stringResource(R.string.adblock_domains_one_per_line_subdomains_too), form.allowlist) { v -> viewModel.change { it.copy(allowlist = v) } }
            Note(
                stringResource(R.string.adblock_blocked_names_get_the_address_0),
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
        PathfinderSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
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
