package com.example.pathfinder_vpn.feature.firewall

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.pathfinder_vpn.config.managed.ManagedPolicyRepository
import com.example.pathfinder_vpn.core.database.FirewallRuleRepository
import com.example.pathfinder_vpn.core.model.FirewallRule
import com.example.pathfinder_vpn.core.model.ProfileSource
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AppChoice(val packageName: String, val label: String)

/** The editor's text fields; [id] null for a new rule. */
data class RuleDraft(
    val id: String? = null,
    val action: FirewallRule.Action = FirewallRule.Action.BLOCK,
    val direction: FirewallRule.Direction = FirewallRule.Direction.OUTBOUND,
    val appPackage: String = "",
    val protocol: FirewallRule.L4 = FirewallRule.L4.ANY,
    val destination: String = "",
    val ports: String = "",
    val priority: String = "100",
    val error: String? = null,
)

data class FirewallUiState(
    /** In evaluation order: organization, provisioning file, then the user's. */
    val rules: List<FirewallRule> = emptyList(),
    val apps: Map<String, String> = emptyMap(),
)

/** Design section 7.4: rules apply to traffic inside the VPN at once, without reconnecting. */
@HiltViewModel
class FirewallViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: FirewallRuleRepository,
    policy: ManagedPolicyRepository,
) : ViewModel() {
    private val apps = MutableStateFlow<List<AppChoice>>(emptyList())
    val appChoices: StateFlow<List<AppChoice>> = apps

    val state: StateFlow<FirewallUiState> = combine(repository.observeAll(), policy.policy, apps) { stored, managed, installed ->
        val order = listOf(ProfileSource.MANAGED_CONFIG, ProfileSource.FILE_IMPORT, ProfileSource.USER)
        FirewallUiState(
            rules = (managed.firewallRules + stored).sortedWith(compareBy<FirewallRule> { order.indexOf(it.source) }.thenBy { it.priority }),
            apps = installed.associate { it.packageName to it.label },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FirewallUiState())

    private val _draft = MutableStateFlow<RuleDraft?>(null)
    val draft: StateFlow<RuleDraft?> = _draft

    init {
        viewModelScope.launch {
            apps.value = withContext(Dispatchers.IO) {
                val pm = context.packageManager
                pm.getInstalledApplications(0)
                    .filter { it.packageName != context.packageName }
                    .map { AppChoice(it.packageName, it.loadLabel(pm).toString()) }
                    .sortedBy { it.label.lowercase() }
            }
        }
    }

    fun edit(rule: FirewallRule?) {
        if (rule?.locked == true) return
        _draft.value = rule?.let {
            RuleDraft(it.id, it.action, it.direction, it.appPackage.orEmpty(), it.protocol, it.destination.orEmpty(), it.ports.orEmpty(), it.priority.toString())
        } ?: RuleDraft()
    }

    fun change(update: (RuleDraft) -> RuleDraft) = _draft.update { it?.let(update)?.copy(error = null) }

    fun cancel() { _draft.value = null }

    fun save() {
        val d = _draft.value ?: return
        val priority = d.priority.trim().toIntOrNull()?.takeIf { it in 0..10_000 }
            ?: return _draft.update { it?.copy(error = "Priority must be a number from 0 to 10000") }
        val rule = FirewallRule(
            id = d.id ?: "user-${UUID.randomUUID()}",
            action = d.action,
            direction = d.direction,
            appPackage = d.appPackage.trim().ifEmpty { null },
            protocol = d.protocol,
            destination = d.destination.trim().ifEmpty { null },
            ports = d.ports.trim().ifEmpty { null }?.takeIf { d.protocol != FirewallRule.L4.ICMP },
            priority = priority,
        )
        rule.problem()?.let { problem -> return _draft.update { it?.copy(error = problem.replaceFirstChar(Char::uppercase)) } }
        viewModelScope.launch {
            repository.upsert(rule)
            _draft.value = null
        }
    }

    fun setEnabled(rule: FirewallRule, enabled: Boolean) {
        if (!rule.locked) viewModelScope.launch { repository.upsert(rule.copy(enabled = enabled)) }
    }

    fun delete(id: String) {
        viewModelScope.launch {
            repository.delete(id)
            _draft.value = null
        }
    }
}
