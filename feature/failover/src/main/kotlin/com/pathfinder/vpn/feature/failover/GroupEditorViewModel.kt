package com.pathfinder.vpn.feature.failover

import com.pathfinder.vpn.core.designsystem.appString
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pathfinder.vpn.config.managed.ManagedPolicyRepository
import com.pathfinder.vpn.core.database.FailoverGroupRepository
import com.pathfinder.vpn.core.database.ProfileRepository
import com.pathfinder.vpn.core.model.ConnectTarget
import com.pathfinder.vpn.core.model.FailoverGroup
import com.pathfinder.vpn.core.model.FailoverPolicy
import com.pathfinder.vpn.core.model.HealthCheck
import com.pathfinder.vpn.core.model.MemberOrder
import com.pathfinder.vpn.core.model.Profile
import com.pathfinder.vpn.core.model.ProfileSource
import com.pathfinder.vpn.core.model.RuntimeFailureAction
import com.pathfinder.vpn.core.model.groupId
import com.pathfinder.vpn.core.model.nameOwner
import com.pathfinder.vpn.tunnel.orchestrator.ConnectionManager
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
    val order: MemberOrder = MemberOrder.PRIORITY,
    val error: String? = null,
    val saved: Boolean = false,
) {
    fun name(profileId: String) = profiles.firstOrNull { it.id == profileId }?.name ?: appString(R.string.failover_missing, profileId)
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
                    order = group.policy.order,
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
            !policy.policy.value.allowUserProfiles -> appString(R.string.failover_your_organization_does_not_allow_adding)
            state.name.isBlank() -> appString(R.string.failover_give_the_group_a_name)
            state.members.isEmpty() -> appString(R.string.failover_add_at_least_one_profile)
            state.connectTimeout.toIntOrNull() !in 1..300 -> appString(R.string.failover_the_time_per_attempt_must_be)
            state.check == CheckType.HTTP && !state.url.trim().let { it.startsWith("https://") || it.startsWith("http://") } ->
                appString(R.string.failover_the_web_address_must_start_with)
            state.check == CheckType.DNS && state.hostname.isBlank() -> appString(R.string.failover_enter_a_name_to_resolve)
            state.check == CheckType.PING && (state.pingHost.isBlank() || ' ' in state.pingHost.trim()) -> appString(R.string.failover_enter_an_address_or_a_name)
            state.checkInterval.toIntOrNull() !in 5..3_600 -> appString(R.string.failover_the_time_between_checks_must_be)
            state.failuresBeforeLost.toIntOrNull() !in 1..10 -> appString(R.string.failover_the_failed_checks_before_switching_must)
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
                    CheckType.HTTP -> httpProbe(base.healthCheck, state.url.trim())
                    CheckType.DNS -> HealthCheck.DnsProbe(state.hostname.trim())
                    CheckType.PING -> HealthCheck.Ping(state.pingHost.trim())
                },
                checkIntervalSec = state.checkInterval.toInt(),
                failuresBeforeLost = state.failuresBeforeLost.toInt(),
                onRuntimeFailure = state.onRuntimeFailure,
                failBack = state.failBack,
                order = state.order,
            ),
            source = ProfileSource.USER,
            locked = false,
        )
        viewModelScope.launch {
            // Names are unique across profiles and groups (a default connection may be given by name).
            if (nameOwner(group.name, profiles.observeAll().first(), groups.observeAll().first(), exceptGroupId = group.id) != null) {
                _state.update { it.copy(error = appString(R.string.failover_name_taken, group.name)) }
                return@launch
            }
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

/** The web check for [url]: an unchanged address keeps the status its file set, which the editor doesn't show. */
internal fun httpProbe(old: HealthCheck, url: String): HealthCheck.HttpProbe =
    (old as? HealthCheck.HttpProbe)?.takeIf { it.url == url } ?: HealthCheck.HttpProbe(url)
