package com.example.pathfinder_vpn.feature.settings

import com.example.pathfinder_vpn.config.managed.ManagedPolicyRepository
import com.example.pathfinder_vpn.core.model.ManagedPolicy
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.pathfinder_vpn.core.datastore.SettingsRepository
import com.example.pathfinder_vpn.core.model.AppSettings
import com.example.pathfinder_vpn.core.model.ThemeMode
import com.example.pathfinder_vpn.core.model.label
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repository: SettingsRepository,
    policyRepository: ManagedPolicyRepository,
) : ViewModel() {
    val policy: StateFlow<ManagedPolicy> = policyRepository.policy
    val problems: StateFlow<List<String>> = policyRepository.problems

    val settings: StateFlow<AppSettings> =
        repository.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    fun setTheme(mode: ThemeMode) {
        viewModelScope.launch { repository.setTheme(mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { repository.setDynamicColor(enabled) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, viewModel: SettingsViewModel = hiltViewModel()) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val policy by viewModel.policy.collectAsStateWithLifecycle()
    val problems by viewModel.problems.collectAsStateWithLifecycle()
    val theme = policy.theme ?: settings.theme

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { TextButton(onClick = onBack) { Text("Back") } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp)) {
            Text("Theme", style = MaterialTheme.typography.titleMedium)
            if (policy.theme != null) Text("Set by your organization.", style = MaterialTheme.typography.bodySmall)
            ThemeMode.entries.forEach { mode ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = theme == mode,
                            enabled = policy.theme == null,
                            role = Role.RadioButton,
                            onClick = { viewModel.setTheme(mode) },
                        )
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RadioButton(selected = theme == mode, onClick = null, enabled = policy.theme == null)
                    Text(
                        when (mode) {
                            ThemeMode.SYSTEM -> "Follow system"
                            ThemeMode.LIGHT -> "Light"
                            ThemeMode.DARK -> "Dark"
                        },
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(
                        value = settings.dynamicColor,
                        role = Role.Switch,
                        onValueChange = viewModel::setDynamicColor,
                    )
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Dynamic color (Android 12+)")
                Switch(checked = settings.dynamicColor, onCheckedChange = null)
            }
            ManagedSection(policy, problems)
        }
    }
}

/** The effective managed policy, so support can see what the MDM set (design section 10.1). */
@Composable
private fun ManagedSection(policy: ManagedPolicy, problems: List<String>) {
    if (!policy.isManaged && problems.isEmpty()) return
    HorizontalDivider(Modifier.padding(vertical = 16.dp))
    Text("Managed by your organization", style = MaterialTheme.typography.titleMedium)
    policy.describe().forEach { Text(it, modifier = Modifier.padding(top = 4.dp)) }
    problems.forEach {
        Text("Ignored: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
}

private fun ManagedPolicy.describe(): List<String> = listOfNotNull(
    "Profiles are provided by the MDM".takeIf { provisioningPayload != null },
    provisioningDirectory?.let { "Provisioning folder: $it" },
    deleteAfterImport?.let { if (it) "Imported files are deleted" else "Imported files are kept in processed/" },
    defaultProfileId?.let { "Default profile: $it" },
    "Connects automatically after a restart".takeIf { autoConnectOnBoot },
    "Adding profiles is not allowed".takeUnless { allowUserProfiles },
    "Switching profiles is not allowed".takeUnless { allowProfileSwitch },
    "Disconnecting is not allowed".takeUnless { allowUserDisconnect },
    allowedProtocols?.let { protocols -> "Allowed protocols: " + protocols.sorted().joinToString { it.label() } },
    theme?.let { "Theme: ${it.name.lowercase()}" },
)
