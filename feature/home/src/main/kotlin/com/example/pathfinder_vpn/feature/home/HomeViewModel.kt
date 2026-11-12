package com.example.pathfinder_vpn.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.pathfinder_vpn.config.managed.ManagedPolicyRepository
import com.example.pathfinder_vpn.core.database.ProfileRepository
import com.example.pathfinder_vpn.core.datastore.SettingsRepository
import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.ManagedPolicy
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.TunnelState
import com.example.pathfinder_vpn.core.model.effectiveDefaultProfileId
import com.example.pathfinder_vpn.core.model.secretRefs
import com.example.pathfinder_vpn.core.secrets.SecretStore
import com.example.pathfinder_vpn.tunnel.orchestrator.ConnectionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class HomeUiState(
    val tunnel: TunnelState = TunnelState.Disconnected,
    val profiles: List<Profile> = emptyList(),
    val selectedId: String? = null,
    val policy: ManagedPolicy = ManagedPolicy(),
) {
    val active: Boolean get() = tunnel is TunnelState.Connecting || tunnel is TunnelState.Connected
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val connectionManager: ConnectionManager,
    private val profiles: ProfileRepository,
    private val settings: SettingsRepository,
    private val secrets: SecretStore,
    policy: ManagedPolicyRepository,
) : ViewModel() {
    // The selection is the default connect target, shared with the QS tile and always-on.
    val uiState: StateFlow<HomeUiState> =
        combine(connectionManager.state, profiles.observeAll(), settings.settings, policy.policy) { tunnel, list, settings, policy ->
            HomeUiState(tunnel, list, effectiveDefaultProfileId(list, settings.defaultProfileId, policy), policy)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    fun select(profileId: String) {
        if (!uiState.value.policy.allowProfileSwitch) return
        viewModelScope.launch { settings.setDefaultProfile(profileId) }
    }

    fun connect() {
        uiState.value.selectedId?.let { connectionManager.connect(ConnectTarget.Single(it)) }
    }

    fun disconnect() {
        if (uiState.value.policy.allowUserDisconnect) connectionManager.disconnect()
    }

    fun delete(profile: Profile) {
        if (profile.locked) return
        viewModelScope.launch {
            profiles.delete(profile.id)
            profile.settings.secretRefs().forEach { secrets.delete(it) }
        }
    }
}
