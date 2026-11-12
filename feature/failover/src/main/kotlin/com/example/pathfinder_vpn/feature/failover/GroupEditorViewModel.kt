package com.example.pathfinder_vpn.feature.failover

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.pathfinder_vpn.config.managed.ManagedPolicyRepository
import com.example.pathfinder_vpn.core.database.FailoverGroupRepository
import com.example.pathfinder_vpn.core.database.ProfileRepository
import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.FailoverGroup
import com.example.pathfinder_vpn.core.model.FailoverPolicy
import com.example.pathfinder_vpn.core.model.HealthCheck
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.ProfileSource
import com.example.pathfinder_vpn.core.model.RuntimeFailureAction
import com.example.pathfinder_vpn.core.model.groupId
import com.example.pathfinder_vpn.tunnel.orchestrator.ConnectionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class CheckType { HANDSHAKE, HTTP, DNS, PING }

data class GroupEditorUiState(
    val loaded: Boolean = false,
    val isNew: Boolean = true,
    /** Provisioned by the admin: shown, not edited. */
    val locked: Boolean = false,
    val name: String = "",
    val members: List<String> = emptyList(),
    val profiles: List<Profile> = emptyList(),
    val check: CheckType = CheckType.HANDSHAKE,
    val url: String = "",
    val hostname: String = "",
    /** Ping target: an address or a name. */
    val pingHost: String = "",
    val connectTimeout: String = "15",
    val checkInterval: String = "30",
    val failuresBeforeLost: String = "2",
    val onRuntimeFailure: RuntimeFailureAction = RuntimeFailureAction.NEXT,
    val failBack: Boolean = false,
    val error: String? = null,
    val saved: Boolean = false,
) {
    fun name(profileId: String) = profiles.firstOrNull { it.id == profileId }?.name ?: "$profileId (missing)"
    val candidates: List<Profile> get() = profiles.filter { it.id !in members }
}

@HiltViewModel
class GroupEditorViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val groups: FailoverGroupRepository,
    private val profiles: ProfileRepository,
    private val connection: ConnectionManager,
    private val policy: ManagedPolicyRepository,
) : ViewModel() {
    private val groupId: String? = savedState.get<String>("groupId")?.takeIf { it != NEW }
    private var existing: FailoverGroup? = null

    private val _state = MutableStateFlow(GroupEditorUiState())
    val state: StateFlow<GroupEditorUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val all = profiles.observeAll().first()
            val group = groupId?.let { groups.get(it) }
            existing = group
            _state.value = if (group == null) {
                GroupEditorUiState(loaded = true, profiles = all)
            } else {
                val check = group.policy.healthCheck
                GroupEditorUiState(
                    loaded = true,
                    isNew = false,
                    locked = group.locked,
                    name = group.name,
                    members = group.profileIds,
                    profiles = all,
                    check = when (check) {
                        HealthCheck.Handshake -> CheckType.HANDSHAKE
                        is HealthCheck.HttpProbe -> CheckType.HTTP
                        is HealthCheck.DnsProbe -> CheckType.DNS
                        is HealthCheck.Ping -> CheckType.PING
                    },
                    url = (check as? HealthCheck.HttpProbe)?.url.orEmpty(),
                    hostname = (check as? HealthCheck.DnsProbe)?.hostname.orEmpty(),
                    pingHost = (check as? HealthCheck.Ping)?.host.orEmpty(),
                    connectTimeout = group.policy.connectTimeoutSec.toString(),
                    checkInterval = group.policy.checkIntervalSec.toString(),
                    failuresBeforeLost = group.policy.failuresBeforeLost.toString(),
                    onRuntimeFailure = group.policy.onRuntimeFailure,
                    failBack = group.policy.failBack,
                )
            }
        }
    }

    fun edit(change: (GroupEditorUiState) -> GroupEditorUiState) {
        if (!_state.value.locked) _state.update { change(it).copy(error = null) }
    }

    fun add(profileId: String) = edit { it.copy(members = it.members + profileId) }

    fun remove(profileId: String) = edit { it.copy(members = it.members - profileId) }

    /** [by] -1 moves up (higher priority), +1 down. */
    fun move(profileId: String, by: Int) = edit { state ->
        val list = state.members.toMutableList()
        val from = list.indexOf(profileId)
        val to = from + by
        if (from < 0 || to !in list.indices) return@edit state
        list.add(to, list.removeAt(from))
        state.copy(members = list)
    }

    fun save() {
        val state = _state.value
        if (state.locked) return
        val problem = when {
            !policy.policy.value.allowUserProfiles -> "Your organization does not allow adding or changing groups"
            state.name.isBlank() -> "Give the group a name"
            state.members.isEmpty() -> "Add at least one profile"
            state.connectTimeout.toIntOrNull() !in 1..300 -> "The time per attempt must be from 1 to 300 seconds"
            state.check == CheckType.HTTP && !state.url.trim().let { it.startsWith("https://") || it.startsWith("http://") } ->
                "The web address must start with https:// or http://"
            state.check == CheckType.DNS && state.hostname.isBlank() -> "Enter a name to resolve"
            state.check == CheckType.PING && (state.pingHost.isBlank() || ' ' in state.pingHost.trim()) -> "Enter an address or a name to ping"
            state.checkInterval.toIntOrNull() !in 5..3_600 -> "The time between checks must be from 5 to 3600 seconds"
            state.failuresBeforeLost.toIntOrNull() !in 1..10 -> "The failed checks before switching must be from 1 to 10"
            else -> null
        }
        if (problem != null) {
            _state.update { it.copy(error = problem) }
            return
        }
        val base = existing?.policy ?: FailoverPolicy()
        val group = FailoverGroup(
            id = existing?.id ?: UUID.randomUUID().toString(),
            name = state.name.trim(),
            profileIds = state.members,
            policy = base.copy(
                connectTimeoutSec = state.connectTimeout.toInt(),
                healthCheck = when (state.check) {
                    CheckType.HANDSHAKE -> HealthCheck.Handshake
                    CheckType.HTTP -> HealthCheck.HttpProbe(state.url.trim())
                    CheckType.DNS -> HealthCheck.DnsProbe(state.hostname.trim())
                    CheckType.PING -> HealthCheck.Ping(state.pingHost.trim())
                },
                checkIntervalSec = state.checkInterval.toInt(),
                failuresBeforeLost = state.failuresBeforeLost.toInt(),
                onRuntimeFailure = state.onRuntimeFailure,
                failBack = state.failBack,
            ),
            source = ProfileSource.USER,
            locked = false,
        )
        viewModelScope.launch {
            groups.upsert(group)
            // A running session on this group restarts with the new order and policy.
            if (connection.state.value.groupId == group.id) connection.connect(ConnectTarget.Group(group.id))
            _state.update { it.copy(saved = true) }
        }
    }

    companion object {
        const val NEW = "new"
    }
}
