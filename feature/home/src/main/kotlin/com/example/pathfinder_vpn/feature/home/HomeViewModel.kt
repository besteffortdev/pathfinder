package com.example.pathfinder_vpn.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.pathfinder_vpn.config.managed.ManagedPolicyRepository
import com.example.pathfinder_vpn.core.database.FailoverGroupRepository
import com.example.pathfinder_vpn.core.database.ProfileRepository
import com.example.pathfinder_vpn.core.datastore.SettingsRepository
import com.example.pathfinder_vpn.core.model.CertRef
import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.FailoverGroup
import com.example.pathfinder_vpn.core.model.ManagedPolicy
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.TunnelState
import com.example.pathfinder_vpn.core.model.effectiveDefaultTarget
import com.example.pathfinder_vpn.core.model.isActive
import com.example.pathfinder_vpn.core.model.secretRefs
import com.example.pathfinder_vpn.core.secrets.SecretStore
import com.example.pathfinder_vpn.tunnel.orchestrator.ConnectionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class HomeUiState(
    val tunnel: TunnelState = TunnelState.Disconnected,
    val profiles: List<Profile> = emptyList(),
    val groups: List<FailoverGroup> = emptyList(),
    val selected: ConnectTarget? = null,
    val policy: ManagedPolicy = ManagedPolicy(),
) {
    val active: Boolean get() = tunnel.isActive

    fun name(profileId: String) = profiles.firstOrNull { it.id == profileId }?.name ?: profileId
    fun groupName(groupId: String) = groups.firstOrNull { it.id == groupId }?.name ?: groupId
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val connectionManager: ConnectionManager,
    private val profiles: ProfileRepository,
    private val groups: FailoverGroupRepository,
    private val settings: SettingsRepository,
    private val secrets: SecretStore,
    policy: ManagedPolicyRepository,
) : ViewModel() {
    // The selection is the default connect target, shared with the QS tile and always-on.
    val uiState: StateFlow<HomeUiState> = combine(
        connectionManager.state, profiles.observeAll(), groups.observeAll(), settings.settings, policy.policy,
    ) { tunnel, list, groupList, settings, policy ->
        HomeUiState(tunnel, list, groupList, effectiveDefaultTarget(list, groupList, settings.defaultTarget, policy), policy)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    fun select(target: ConnectTarget) {
        if (!uiState.value.policy.allowProfileSwitch) return
        viewModelScope.launch { settings.setDefaultTarget(target) }
    }

    fun connect() {
        uiState.value.selected?.let(connectionManager::connect)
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

    fun delete(group: FailoverGroup) {
        if (group.locked) return
        viewModelScope.launch { groups.delete(group.id) }
    }

    /** The user's own OpenVPN or SSL VPN sign-in, also on admin-provisioned profiles, which often come without it. */
    fun setSignIn(profile: Profile, username: String, password: String) {
        val settings = profile.settings
        if (username.isBlank() || !profile.asksSignIn) return
        viewModelScope.launch {
            val user = secrets.put(username.trim())
            val pass = secrets.put(password)
            val (updated, old) = when (settings) {
                is ProtocolSettings.OpenVpn -> settings.copy(usernameRef = user, passwordRef = pass) to listOf(settings.usernameRef, settings.passwordRef)
                is ProtocolSettings.SslVpn -> settings.copy(usernameRef = user, passwordRef = pass) to listOf(settings.usernameRef, settings.passwordRef)
                else -> return@launch
            }
            profiles.upsert(profile.copy(settings = updated, updatedAt = Instant.now()))
            old.filterNotNull().forEach { secrets.delete(it) }
        }
    }

    /** Picking an alias in the system dialog also grants it to the app; a locked profile keeps its alias. */
    fun setCertificate(profile: Profile, alias: String) {
        if (profile.locked || profile.keyChainAlias == alias) return
        val cert = CertRef(alias)
        val updated = when (val settings = profile.settings) {
            is ProtocolSettings.OpenVpn -> settings.copy(clientCert = cert)
            is ProtocolSettings.Ikev2 -> when (val auth = settings.auth) {
                is ProtocolSettings.Ikev2.Auth.Certificate -> settings.copy(auth = auth.copy(clientCert = cert))
                is ProtocolSettings.Ikev2.Auth.EapTls -> settings.copy(auth = auth.copy(clientCert = cert))
                is ProtocolSettings.Ikev2.Auth.CertificateAndEap -> settings.copy(auth = auth.copy(clientCert = cert))
                else -> return
            }
            else -> return
        }
        viewModelScope.launch { profiles.upsert(profile.copy(settings = updated, updatedAt = Instant.now())) }
    }
}

/** The KeyChain certificate the profile uses, if any. */
internal val Profile.keyChainAlias: String?
    get() = when (val settings = settings) {
        is ProtocolSettings.OpenVpn -> settings.clientCert?.keyChainAlias
        is ProtocolSettings.Ikev2 -> when (val auth = settings.auth) {
            is ProtocolSettings.Ikev2.Auth.Certificate -> auth.clientCert.keyChainAlias
            is ProtocolSettings.Ikev2.Auth.EapTls -> auth.clientCert.keyChainAlias
            is ProtocolSettings.Ikev2.Auth.CertificateAndEap -> auth.clientCert.keyChainAlias
            else -> null
        }
        else -> null
    }

/** The .ovpn asks for a username and password (see OvpnParser, which normalises the line); SSL VPNs always do. */
internal val Profile.asksSignIn: Boolean
    get() = when (val settings = settings) {
        is ProtocolSettings.OpenVpn -> settings.ovpnConfig.lineSequence().any { it.trim() == "auth-user-pass" }
        is ProtocolSettings.SslVpn -> true
        else -> false
    }
