package com.example.pathfinder_vpn.feature.splittunnel

import com.example.pathfinder_vpn.core.designsystem.appString
import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.pathfinder_vpn.config.managed.ManagedPolicyRepository
import com.example.pathfinder_vpn.core.database.ProfileRepository
import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.ManagedPolicy
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.SplitTunnel
import com.example.pathfinder_vpn.core.model.SplitTunnel.AppMode
import com.example.pathfinder_vpn.core.model.TunnelState
import com.example.pathfinder_vpn.core.model.groupId
import com.example.pathfinder_vpn.tunnel.api.RouteCalculator
import com.example.pathfinder_vpn.tunnel.orchestrator.ConnectionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AppEntry(val packageName: String, val label: String, val system: Boolean)

data class SplitTunnelUiState(
    val profile: Profile? = null,
    val appMode: AppMode = AppMode.ALL,
    val packages: Set<String> = emptySet(),
    val includedRoutes: String = "",
    val excludedRoutes: String = "",
    val allowLan: Boolean = false,
    val apps: List<AppEntry> = emptyList(),
    val query: String = "",
    val showSystem: Boolean = false,
    val error: String? = null,
    val saved: Boolean = false,
) {
    /** Admin-provisioned profiles are shown, not edited. */
    val readOnly: Boolean get() = profile?.locked != false

    val visibleApps: List<AppEntry>
        get() = apps.filter { app ->
            (showSystem || !app.system || app.packageName in packages) &&
                (query.isBlank() || app.label.contains(query, ignoreCase = true) || app.packageName.contains(query, ignoreCase = true))
        }
}

@HiltViewModel
class SplitTunnelViewModel @Inject constructor(
    savedState: SavedStateHandle,
    @ApplicationContext private val context: Context,
    private val profiles: ProfileRepository,
    private val connection: ConnectionManager,
    policyRepository: ManagedPolicyRepository,
) : ViewModel() {
    private val profileId: String = checkNotNull(savedState["profileId"])
    val policy: StateFlow<ManagedPolicy> = policyRepository.policy

    private val _state = MutableStateFlow(SplitTunnelUiState())
    val state: StateFlow<SplitTunnelUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val profile = profiles.get(profileId) ?: return@launch
            val split = profile.network.splitTunnel
            _state.update {
                it.copy(
                    profile = profile,
                    appMode = split.appMode,
                    packages = split.packages.toSet(),
                    includedRoutes = split.includedRoutes.joinToString("\n"),
                    excludedRoutes = split.excludedRoutes.joinToString("\n"),
                    allowLan = split.allowLan,
                )
            }
            val apps = withContext(Dispatchers.IO) { installedApps() }
            _state.update { it.copy(apps = apps) }
        }
    }

    fun edit(change: (SplitTunnelUiState) -> SplitTunnelUiState) {
        if (!_state.value.readOnly) _state.update { change(it).copy(error = null) }
    }

    fun setQuery(query: String) = _state.update { it.copy(query = query) }

    fun setShowSystem(show: Boolean) = _state.update { it.copy(showSystem = show) }

    fun toggle(packageName: String) = edit {
        it.copy(packages = if (packageName in it.packages) it.packages - packageName else it.packages + packageName)
    }

    fun save() {
        val state = _state.value
        val profile = state.profile ?: return
        if (state.readOnly) return
        val included = state.includedRoutes.routes()
        val excluded = state.excludedRoutes.routes()
        val bad = (included + excluded).filterNot(RouteCalculator::isCidr)
        if (bad.isNotEmpty()) {
            _state.update { it.copy(error = appString(R.string.split_not_a_route_address_prefix, bad.joinToString())) }
            return
        }
        val split = SplitTunnel(
            appMode = state.appMode,
            packages = if (state.appMode == AppMode.ALL) emptyList() else state.packages.sorted(),
            includedRoutes = included,
            excludedRoutes = excluded,
            allowLan = state.allowLan,
        )
        viewModelScope.launch {
            profiles.upsert(profile.copy(network = profile.network.copy(splitTunnel = split), updatedAt = Instant.now()))
            reconnectIfActive(profile.id)
            _state.update { it.copy(saved = true) }
        }
    }

    /** The tun is built at connect time, so a running session restarts to apply the change. */
    private fun reconnectIfActive(id: String) {
        val tunnel = connection.state.value
        val active = (tunnel as? TunnelState.Connected)?.profileId ?: (tunnel as? TunnelState.Connecting)?.profileId
        if (active != id) return
        connection.connect(tunnel.groupId?.let(ConnectTarget::Group) ?: ConnectTarget.Single(id))
    }

    private fun installedApps(): List<AppEntry> {
        val pm = context.packageManager
        return pm.getInstalledApplications(0)
            .filter { it.packageName != context.packageName }
            .map { AppEntry(it.packageName, it.loadLabel(pm).toString(), it.flags and ApplicationInfo.FLAG_SYSTEM != 0) }
            .sortedBy { it.label.lowercase() }
    }
}

private val SEPARATORS = Regex("[\\s,;]+")

private fun String.routes() = split(SEPARATORS).filter { it.isNotEmpty() }
