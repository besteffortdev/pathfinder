package com.example.pathfinder_vpn.feature.home

import com.example.pathfinder_vpn.core.designsystem.appString
import android.content.Context
import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.pathfinder_vpn.config.format.ProfileExport
import com.example.pathfinder_vpn.config.format.ProfileFormat
import com.example.pathfinder_vpn.config.format.ProfileFormats
import com.example.pathfinder_vpn.config.format.ProvisioningCrypto
import com.example.pathfinder_vpn.config.managed.ManagedPolicyRepository
import com.example.pathfinder_vpn.core.database.FailoverGroupRepository
import com.example.pathfinder_vpn.core.database.ProfileRepository
import com.example.pathfinder_vpn.core.datastore.SettingsRepository
import com.example.pathfinder_vpn.core.model.CertRef
import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.FailoverGroup
import com.example.pathfinder_vpn.core.model.isMesh
import com.example.pathfinder_vpn.core.model.joinKeyRef
import com.example.pathfinder_vpn.core.model.withoutJoinKey
import com.example.pathfinder_vpn.core.model.ManagedPolicy
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.ProfileSource
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.Transport
import com.example.pathfinder_vpn.core.model.TunnelState
import com.example.pathfinder_vpn.core.model.supportsTransport
import com.example.pathfinder_vpn.core.model.transportProblem
import com.example.pathfinder_vpn.core.model.copyName
import com.example.pathfinder_vpn.core.model.effectiveDefaultTarget
import com.example.pathfinder_vpn.core.model.isActive
import com.example.pathfinder_vpn.core.model.mapSecretRefs
import com.example.pathfinder_vpn.core.model.secretRefs
import com.example.pathfinder_vpn.core.model.splitCredentials
import com.example.pathfinder_vpn.core.model.TransportEndpoints
import com.example.pathfinder_vpn.tunnel.api.Relay
import com.example.pathfinder_vpn.tunnel.api.RelayFactory
import com.example.pathfinder_vpn.tunnel.api.RelayStatusSource
import kotlin.coroutines.cancellation.CancellationException
import com.example.pathfinder_vpn.core.secrets.SecretStore
import com.example.pathfinder_vpn.tunnel.api.EngineFiles
import com.example.pathfinder_vpn.tunnel.api.DeviceIdentity
import com.example.pathfinder_vpn.tunnel.orchestrator.ConnectionManager
import com.example.pathfinder_vpn.tunnel.orchestrator.HealthStatus
import com.example.pathfinder_vpn.tunnel.orchestrator.HealthStatusSource
import com.example.pathfinder_vpn.tunnel.orchestrator.Throughput
import com.example.pathfinder_vpn.tunnel.orchestrator.ThroughputMonitor
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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

    /** The user's own profiles can be edited while no tunnel uses their secrets. */
    fun canEdit(profile: Profile) = !profile.locked && !active && policy.allowUserProfiles && policy.allows(profile.protocol)

    /** A copy is a new user profile; admin-provisioned ones are not copied (the copy would be editable). */
    fun canClone(profile: Profile) = !profile.locked && policy.allowUserProfiles && policy.allows(profile.protocol)

    /**
     * Mesh VPN sign-in with the browser: forgets the device's identity, so the next connection
     * registers again. Not for a locked profile with a join key (the key would register it again).
     */
    fun canBrowserSignIn(profile: Profile): Boolean {
        if (!profile.settings.isMesh) return false
        return profile.enabled && policy.allows(profile.protocol) && (profile.settings.joinKeyRef == null || !profile.locked) &&
            (policy.allowProfileSwitch || selected == ConnectTarget.Single(profile.id))
    }

    /** Bulk selection: unlocked profiles, while no tunnel runs. */
    fun canSelect(profile: Profile) = !profile.locked && !active
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connectionManager: ConnectionManager,
    private val profiles: ProfileRepository,
    private val groups: FailoverGroupRepository,
    private val settings: SettingsRepository,
    private val secrets: SecretStore,
    policy: ManagedPolicyRepository,
    throughputMonitor: ThroughputMonitor,
    healthSource: HealthStatusSource,
    private val relays: RelayFactory,
    relayStatus: RelayStatusSource,
    private val identities: Map<Protocol, @JvmSuppressWildcards DeviceIdentity>,
) : ViewModel() {
    /** The connected profile's checks, for the box under the graph. */
    val health: StateFlow<HealthStatus?> = healthSource.status

    /** The running session's WebSocket relay, if it has one. */
    val relay: StateFlow<Relay?> = relayStatus.active

    /** Sampled only while Home is visible (and for 5 s after). */
    val throughput: StateFlow<Throughput?> = throughputMonitor.throughput
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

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

    /** While a tunnel runs: make [target] the default and move the session to it (traffic stays blocked until it connects). */
    fun switchTo(target: ConnectTarget) {
        if (!uiState.value.policy.allowProfileSwitch) return
        viewModelScope.launch {
            settings.setDefaultTarget(target)
            connectionManager.connect(target)
        }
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
            profile.secretRefs().forEach { secrets.delete(it) }
        }
    }

    /** Deletes the unlocked profiles among [ids] in one transaction, then their secrets. */
    fun delete(ids: Collection<String>) {
        val state = uiState.value
        if (state.active) return
        val doomed = state.profiles.filter { it.id in ids && !it.locked }
        if (doomed.isEmpty()) return
        viewModelScope.launch {
            profiles.applyImport(upsert = emptyList(), delete = doomed.map { it.id })
            doomed.flatMap { it.secretRefs() }.forEach { secrets.delete(it) }
        }
    }

    fun setEnabled(ids: Collection<String>, enabled: Boolean) {
        val state = uiState.value
        if (state.active) return
        val changed = state.profiles.filter { it.id in ids && !it.locked && it.enabled != enabled }
        if (changed.isEmpty()) return
        val now = Instant.now()
        viewModelScope.launch { profiles.applyImport(upsert = changed.map { it.copy(enabled = enabled, updatedAt = now) }, delete = emptyList()) }
    }

    /**
     * Carries [profile] over a WebSocket relay from its next connection, with basic auth when
     * [credentials] are given; null [transport]: directly.
     */
    fun setTransport(profile: Profile, transport: Transport.WebSocket?, credentials: RelayCredentials?) {
        if (!uiState.value.canEdit(profile) || !profile.protocol.supportsTransport()) return
        if (transport != null && transportProblem(transport, profile.settings) != null) return
        viewModelScope.launch {
            val old = profile.network.transport?.secretRefs().orEmpty()
            val ref = if (transport != null && credentials != null) secrets.put("${credentials.username}:${credentials.password}") else null
            profiles.upsert(
                profile.copy(network = profile.network.copy(transport = transport?.copy(credentialsRef = ref)), updatedAt = Instant.now()),
            )
            old.forEach { secrets.delete(it) }
        }
    }

    /** The relay's saved basic auth, for its dialog. */
    suspend fun relayCredentials(profile: Profile): RelayCredentials? {
        val ref = (profile.network.transport as? Transport.WebSocket)?.credentialsRef ?: return null
        val (user, password) = splitCredentials(secrets.get(ref) ?: return null)
        return RelayCredentials(user, password)
    }

    /** Opens one WebSocket to [transport]'s server (outside any VPN: none runs while editing). */
    suspend fun testRelay(profile: Profile, transport: Transport.WebSocket, credentials: RelayCredentials?): String {
        val target = transport.target ?: TransportEndpoints.target(profile.settings) ?: return TransportEndpoints.noTarget(profile.settings)
        val mode = TransportEndpoints.mode(profile.settings, transport.mode)
        return try {
            relays.webSocket(transport, target, mode, credentials?.let { "${it.username}:${it.password}" }, protect = { true }, resolve = { java.net.InetAddress.getAllByName(it).toList() }).close()
            appString(if (mode == TransportEndpoints.Mode.TCP) R.string.home_relay_test_ok_tcp else R.string.home_relay_test_ok_udp, target)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            appString(R.string.home_relay_test_failed, e.message ?: e.javaClass.simpleName)
        }
    }

    /** A user copy with its own copies of the secrets, so deleting one never breaks the other. */
    fun clone(profile: Profile) {
        val state = uiState.value
        if (!state.canClone(profile)) return
        viewModelScope.launch {
            val copies = profile.secretRefs().associateWith { secrets.put(secrets.get(it).orEmpty()) }
            val copy = profile.mapSecretRefs { copies.getValue(it) }.copy(
                id = UUID.randomUUID().toString(),
                name = copyName(profile.name, state.profiles.map { it.name } + state.groups.map { it.name }),
                source = ProfileSource.USER,
                locked = false,
                updatedAt = Instant.now(),
            )
            profiles.upsert(copy)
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

    /** Whether [profile]'s protocol has a device ID to show (ZeroTier: the admin authorizes it). */
    fun hasDeviceId(profile: Profile) = profile.protocol in identities

    /** [profile]'s device ID, its identity created now when it has never connected. */
    suspend fun deviceId(profile: Profile): Result<String> = try {
        Result.success(identities.getValue(profile.protocol).deviceId(profile.id))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    /** See [HomeUiState.canBrowserSignIn]: drops the join key, forgets the identity and connects, which opens the sign-in page. */
    fun browserSignIn(profile: Profile) {
        if (!profile.settings.isMesh) return
        if (!uiState.value.canBrowserSignIn(profile)) return
        viewModelScope.launch {
            if (connectionManager.state.value.isActive) {
                connectionManager.disconnect()
                withTimeoutOrNull(STOP_WAIT_MS) { connectionManager.state.first { !it.isActive } }
            }
            profile.settings.joinKeyRef?.let { key ->
                profiles.upsert(profile.copy(settings = profile.settings.withoutJoinKey(), updatedAt = Instant.now()))
                secrets.delete(key)
            }
            withContext(Dispatchers.IO) { EngineFiles.forget(context, profile.id) }
            val target = ConnectTarget.Single(profile.id)
            settings.setDefaultTarget(target)
            connectionManager.connect(target)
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

    /** The file chosen in the export dialog, kept until the save picker returns. */
    private var pendingExport: ProfileExport? = null

    /** The result of an export, for a dialog. */
    val exportMessage = MutableStateFlow<String?>(null)

    /** Writes [profile] as [format]; a file format is then saved with [saveExport]. Null on failure. */
    suspend fun prepareExport(profile: Profile, format: ProfileFormat, credentials: Boolean, password: CharArray?): ProfileExport? = try {
        val values = profile.secretRefs().associateWith { secrets.get(it) }
        withContext(Dispatchers.Default) {
            val export = ProfileFormats.write(profile, format, credentials) { values[it] }
            val text = password?.let { ProvisioningCrypto.encrypt(export.text, it) } ?: export.text
            export.copy(text = text, notes = export.notes + listOfNotNull(appString(R.string.home_protected_with_a_password).takeIf { password != null }))
        }.also { if (format != ProfileFormat.WIREGUARD_QR) pendingExport = it }
    } catch (e: Exception) {
        exportMessage.value = appString(R.string.home_could_not_export, profile.name, e.message)
        null
    } finally {
        password?.fill(' ')
    }

    fun saveExport(resolver: ContentResolver, uri: Uri?) {
        val export = pendingExport ?: return
        pendingExport = null
        if (uri == null) return
        viewModelScope.launch(Dispatchers.IO) {
            exportMessage.value = try {
                checkNotNull(resolver.openOutputStream(uri, "wt")) { appString(R.string.home_the_file_can_t_be_written) }.use { it.write(export.text.toByteArray()) }
                (listOf("Saved.") + export.notes).joinToString("\n\n")
            } catch (e: Exception) {
                appString(R.string.home_could_not_save_the_file, e.message)
            }
        }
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

private const val STOP_WAIT_MS = 10_000L
