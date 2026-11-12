package com.example.pathfinder_vpn.feature.wizard

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.pathfinder_vpn.config.parsers.WireGuardConf
import com.example.pathfinder_vpn.config.parsers.WireGuardConfParser
import com.example.pathfinder_vpn.config.managed.ManagedPolicyRepository
import com.example.pathfinder_vpn.core.database.ProfileRepository
import com.example.pathfinder_vpn.core.datastore.SettingsRepository
import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.ManagedPolicy
import com.example.pathfinder_vpn.core.model.NetworkOptions
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.ProfileSource
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.TunnelState
import com.example.pathfinder_vpn.core.secrets.SecretStore
import com.example.pathfinder_vpn.tunnel.api.WireGuardKeys
import com.example.pathfinder_vpn.tunnel.orchestrator.ConnectionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class WizardStep { PROTOCOL, SOURCE, MANUAL, NAME }

/** The manual form is one interface and one peer; files and QR codes may carry more peers. */
data class ManualForm(
    val privateKey: String = "",
    val publicKey: String? = null,
    val addresses: String = "",
    val dns: String = "",
    val peerPublicKey: String = "",
    val presharedKey: String = "",
    val endpoint: String = "",
    val allowedIps: String = "0.0.0.0/0, ::/0",
    val keepalive: String = "",
)

data class WizardUiState(
    val step: WizardStep = WizardStep.PROTOCOL,
    val manual: ManualForm = ManualForm(),
    val conf: WireGuardConf? = null,
    val name: String = "",
    val connectAfterSave: Boolean = false,
    val saving: Boolean = false,
    val error: String? = null,
    val saved: Saved? = null,
) {
    data class Saved(val profileId: String, val connect: Boolean)
}

@HiltViewModel
class WizardViewModel @Inject constructor(
    private val profiles: ProfileRepository,
    private val settings: SettingsRepository,
    private val secrets: SecretStore,
    private val keys: WireGuardKeys,
    private val connectionManager: ConnectionManager,
    policyRepository: ManagedPolicyRepository,
) : ViewModel() {
    val policy: StateFlow<ManagedPolicy> = policyRepository.policy

    // Compose state rather than a flow: text fields need synchronous updates.
    var uiState by mutableStateOf(WizardUiState())
        private set

    /** Switching tunnels in place is not supported yet, so "connect now" needs an idle tunnel. */
    val canConnectNow: StateFlow<Boolean> = connectionManager.state
        .map { it.isIdle() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), connectionManager.state.value.isIdle())

    private var confFromManual = false

    /** False when already on the first step: the caller leaves the wizard. */
    fun back(): Boolean {
        if (uiState.saving) return true
        val previous = when (uiState.step) {
            WizardStep.PROTOCOL -> return false
            WizardStep.SOURCE -> WizardStep.PROTOCOL
            WizardStep.MANUAL -> WizardStep.SOURCE
            WizardStep.NAME -> if (confFromManual) WizardStep.MANUAL else WizardStep.SOURCE
        }
        uiState = uiState.copy(step = previous, error = null)
        return true
    }

    fun pickProtocol(protocol: Protocol) {
        if (protocol == Protocol.WIREGUARD && policy.value.allows(protocol)) uiState = uiState.copy(step = WizardStep.SOURCE, error = null)
    }

    fun openManual() {
        uiState = uiState.copy(step = WizardStep.MANUAL, error = null)
    }

    fun importFile(resolver: ContentResolver, uri: Uri) {
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) { runCatching { resolver.read(uri) } }
            file.fold(
                onSuccess = { (name, text) -> accept(text, name?.substringBeforeLast('.'), fromManual = false) },
                onFailure = { uiState = uiState.copy(error = "Could not read the file: ${it.message}") },
            )
        }
    }

    fun importQr(text: String) = accept(text, suggestedName = null, fromManual = false)

    fun updateManual(transform: (ManualForm) -> ManualForm) {
        val old = uiState.manual
        val new = transform(old)
        val derived = if (new.privateKey == old.privateKey) new else new.copy(publicKey = keys.publicKey(new.privateKey.trim()))
        uiState = uiState.copy(manual = derived)
    }

    fun generateKeyPair() = updateManual { it.copy(privateKey = keys.generatePrivateKey()) }

    /** Goes through the same parser as a file, so there is one set of validation rules. */
    fun submitManual() {
        val form = uiState.manual
        val text = buildString {
            appendLine("[Interface]")
            appendLine("PrivateKey = ${form.privateKey.trim()}")
            appendLine("Address = ${form.addresses}")
            if (form.dns.isNotBlank()) appendLine("DNS = ${form.dns}")
            appendLine("[Peer]")
            appendLine("PublicKey = ${form.peerPublicKey.trim()}")
            if (form.presharedKey.isNotBlank()) appendLine("PresharedKey = ${form.presharedKey.trim()}")
            appendLine("Endpoint = ${form.endpoint.trim()}")
            appendLine("AllowedIPs = ${form.allowedIps}")
            if (form.keepalive.isNotBlank()) appendLine("PersistentKeepalive = ${form.keepalive.trim()}")
        }
        accept(text, suggestedName = null, fromManual = true)
    }

    fun setName(name: String) {
        uiState = uiState.copy(name = name)
    }

    fun setConnectAfterSave(connect: Boolean) {
        uiState = uiState.copy(connectAfterSave = connect)
    }

    fun save() {
        val state = uiState
        val conf = state.conf ?: return
        if (state.saving || state.name.isBlank()) return
        // The MDM can change the policy while the wizard is open.
        if (!policy.value.allowUserProfiles || !policy.value.allows(Protocol.WIREGUARD)) {
            uiState = state.copy(error = "Your organization does not allow adding this profile")
            return
        }
        uiState = state.copy(saving = true, error = null)
        viewModelScope.launch {
            try {
                val profile = conf.toProfile(state.name.trim())
                profiles.upsert(profile)
                settings.setDefaultTarget(ConnectTarget.Single(profile.id))
                uiState = uiState.copy(saved = WizardUiState.Saved(profile.id, state.connectAfterSave && canConnectNow.value))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                uiState = uiState.copy(saving = false, error = "Could not save the profile: ${e.message}")
            }
        }
    }

    fun connect(profileId: String) = connectionManager.connect(ConnectTarget.Single(profileId))

    private fun accept(text: String, suggestedName: String?, fromManual: Boolean) {
        WireGuardConfParser.parse(text).fold(
            onSuccess = { conf ->
                confFromManual = fromManual
                uiState = uiState.copy(
                    step = WizardStep.NAME,
                    conf = conf,
                    name = suggestedName ?: uiState.name,
                    error = null,
                )
            },
            onFailure = { uiState = uiState.copy(error = it.message) },
        )
    }

    /** Key material goes to the secret store; the profile keeps only the references. */
    private suspend fun WireGuardConf.toProfile(name: String) = Profile(
        id = UUID.randomUUID().toString(),
        name = name,
        protocol = Protocol.WIREGUARD,
        source = ProfileSource.USER,
        locked = false,
        network = NetworkOptions(dnsServers = dnsServers, searchDomains = searchDomains, mtu = mtu),
        settings = ProtocolSettings.WireGuard(
            privateKeyRef = secrets.put(privateKey),
            addresses = addresses,
            listenPort = listenPort,
            peers = peers.map { peer ->
                ProtocolSettings.WireGuard.Peer(
                    publicKey = peer.publicKey,
                    presharedKeyRef = peer.presharedKey?.let { secrets.put(it) },
                    endpoint = peer.endpoint,
                    allowedIps = peer.allowedIps,
                    persistentKeepalive = peer.persistentKeepalive,
                )
            },
        ),
        updatedAt = Instant.now(),
    )
}

private fun TunnelState.isIdle() = this is TunnelState.Disconnected || this is TunnelState.Error

private const val MAX_CONF_BYTES = 64 * 1024

/** Display name and text of a picked document. The picker is unfiltered, so the size is capped. */
private fun ContentResolver.read(uri: Uri): Pair<String?, String> {
    val name = query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
    val buffer = ByteArray(MAX_CONF_BYTES + 1)
    var size = 0
    (openInputStream(uri) ?: error("the file could not be opened")).use { input ->
        while (size < buffer.size) {
            val read = input.read(buffer, size, buffer.size - size)
            if (read < 0) break
            size += read
        }
    }
    check(size <= MAX_CONF_BYTES) { "it is too large to be a WireGuard configuration" }
    return name to String(buffer, 0, size)
}
