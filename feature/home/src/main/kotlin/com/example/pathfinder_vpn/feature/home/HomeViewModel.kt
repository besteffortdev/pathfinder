package com.example.pathfinder_vpn.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.pathfinder_vpn.core.database.ProfileRepository
import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.NetworkOptions
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.ProfileSource
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.SecretRef
import com.example.pathfinder_vpn.core.model.TunnelState
import com.example.pathfinder_vpn.tunnel.orchestrator.ConnectionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class HomeUiState(
    val tunnel: TunnelState = TunnelState.Disconnected,
    val profiles: List<Profile> = emptyList(),
    val selectedId: String? = null,
) {
    val active: Boolean get() = tunnel is TunnelState.Connecting || tunnel is TunnelState.Connected
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val connectionManager: ConnectionManager,
    private val profiles: ProfileRepository,
) : ViewModel() {
    // TODO(Phase 1): persist the selection as the default connect target in DataStore.
    private val selected = MutableStateFlow<String?>(null)

    val uiState: StateFlow<HomeUiState> =
        combine(connectionManager.state, profiles.observeAll(), selected) { tunnel, list, selectedId ->
            HomeUiState(tunnel, list, selectedId?.takeIf { id -> list.any { it.id == id } } ?: list.firstOrNull()?.id)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    fun select(profileId: String) {
        selected.value = profileId
    }

    fun connect() {
        uiState.value.selectedId?.let { connectionManager.connect(ConnectTarget.Single(it)) }
    }

    fun disconnect() = connectionManager.disconnect()

    /** TODO(Phase 1): replaced by the "+" wizard. */
    fun addDemoProfile() {
        viewModelScope.launch {
            profiles.upsert(
                Profile(
                    id = "demo",
                    name = "Demo (fake engine)",
                    protocol = Protocol.WIREGUARD,
                    source = ProfileSource.USER,
                    locked = false,
                    network = NetworkOptions(),
                    settings = ProtocolSettings.WireGuard(
                        privateKeyRef = SecretRef("demo"),
                        addresses = listOf("10.111.0.2/32"),
                        peers = emptyList(),
                    ),
                    updatedAt = Instant.now(),
                ),
            )
        }
    }
}
