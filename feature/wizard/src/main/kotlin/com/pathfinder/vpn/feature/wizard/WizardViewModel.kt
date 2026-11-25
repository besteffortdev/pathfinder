package com.pathfinder.vpn.feature.wizard

import com.pathfinder.vpn.core.designsystem.appString
import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pathfinder.vpn.config.parsers.OvpnConfig
import com.pathfinder.vpn.config.parsers.OvpnParser
import com.pathfinder.vpn.config.parsers.SswanParser
import com.pathfinder.vpn.config.parsers.WireGuardConf
import com.pathfinder.vpn.core.model.CertRef
import com.pathfinder.vpn.config.parsers.WireGuardConfParser
import com.pathfinder.vpn.config.managed.ManagedPolicyRepository
import com.pathfinder.vpn.core.database.FailoverGroupRepository
import com.pathfinder.vpn.core.database.ProfileRepository
import com.pathfinder.vpn.core.datastore.SettingsRepository
import com.pathfinder.vpn.core.model.ConnectTarget
import com.pathfinder.vpn.core.model.joinKeyRef
import com.pathfinder.vpn.core.model.nameKey
import com.pathfinder.vpn.core.model.nameOwner
import com.pathfinder.vpn.core.model.ManagedPolicy
import com.pathfinder.vpn.core.model.NetworkOptions
import com.pathfinder.vpn.core.model.Profile
import com.pathfinder.vpn.core.model.ProfileSource
import com.pathfinder.vpn.core.model.Protocol
import com.pathfinder.vpn.core.model.ProtocolSettings
import com.pathfinder.vpn.core.model.TunnelState
import com.pathfinder.vpn.core.model.secretRefs
import com.pathfinder.vpn.core.secrets.SecretStore
import com.pathfinder.vpn.tunnel.api.DeviceSignIn
import com.pathfinder.vpn.tunnel.api.EngineFiles
import com.pathfinder.vpn.tunnel.api.WireGuardKeys
import com.pathfinder.vpn.tunnel.orchestrator.ConnectionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.Base64
import java.util.UUID
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class WizardStep { PROTOCOL, SOURCE, MANUAL, NAME, PROVIDER }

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

/** What an OpenVPN profile needs besides its .ovpn file. */
data class OvpnForm(
    val config: OvpnConfig,
    val username: String = config.username.orEmpty(),
    val password: String = config.password.orEmpty(),
    val keyPassword: String = "",
    val certAlias: String? = null,
) {
    /** Why Save is not possible yet, or null. */
    val missing: String?
        get() = when {
            config.needsCredentials && username.isBlank() -> appString(R.string.wizard_enter_the_username)
            config.keyEncrypted && keyPassword.isEmpty() -> appString(R.string.wizard_enter_the_private_key_passphrase)
            config.needsCertificate && certAlias == null -> appString(R.string.wizard_choose_the_client_certificate)
            else -> null
        }
}

data class WizardUiState(
    val step: WizardStep = WizardStep.PROTOCOL,
    val protocol: Protocol = Protocol.WIREGUARD,
    val manual: ManualForm = ManualForm(),
    val conf: WireGuardConf? = null,
    val ovpn: OvpnForm? = null,
    val ikev2: Ikev2Form = Ikev2Form(),
    val sslVpn: SslVpnForm = SslVpnForm(),
    val zerotier: ZerotierForm = ZerotierForm(),
    val mesh: MeshForm = MeshForm(),
    val provider: ServerProvider = ServerProvider.MULLVAD,
    val servers: ServerPicker = ServerPicker(),
    val mullvadAccount: String = "",
    val proton: ProtonForm = ProtonForm(),
    val meshSignIn: MeshSignInState = MeshSignInState.Idle,
    val name: String = "",
    val connectAfterSave: Boolean = false,
    val saving: Boolean = false,
    val error: String? = null,
    val saved: Saved? = null,
    /** The profile being edited; null when adding one. */
    val editing: Profile? = null,
    /** The step an edit opens on: Back there leaves the wizard. */
    val editStart: WizardStep? = null,
    /** False while the edited profile loads, and for good if it cannot be (see [error]). */
    val ready: Boolean = true,
) {
    data class Saved(val profileId: String, val connect: Boolean)
}

@HiltViewModel
class WizardViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val deviceSignIns: Map<Protocol, @JvmSuppressWildcards DeviceSignIn>,
    private val profiles: ProfileRepository,
    private val groups: FailoverGroupRepository,
    private val settings: SettingsRepository,
    private val secrets: SecretStore,
    private val keys: WireGuardKeys,
    private val connectionManager: ConnectionManager,
    policyRepository: ManagedPolicyRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    val policy: StateFlow<ManagedPolicy> = policyRepository.policy

    // Compose state rather than a flow: text fields need synchronous updates.
    var uiState by mutableStateOf(WizardUiState())
        private set

    /** Fires when the browser sign-in has succeeded, to bring the wizard back over the browser. */
    val signedIn = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private var signInJob: Job? = null
    /** The mesh identity from [signInMesh], kept by [save] or discarded with the wizard. */
    private var pendingIdentity: Pair<String, String>? = null

    /** Proton's signed-in session, held only while the wizard is open; ended after the import. */
    private var protonSession: Proton.Session? = null
    private var protonJob: Job? = null

    /** Switching tunnels in place is not supported yet, so "connect now" needs an idle tunnel. */
    val canConnectNow: StateFlow<Boolean> = connectionManager.state
        .map { it.isIdle() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), connectionManager.state.value.isIdle())

    private var confFromManual = false

    init {
        Proton.appVersion = Proton.appVersion(
            runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull(),
        )
        // The "edit/{profileId}" route.
        savedStateHandle.get<String>("profileId")?.let(::loadForEdit)
    }

    private fun loadForEdit(id: String) {
        uiState = uiState.copy(ready = false)
        viewModelScope.launch {
            uiState = try {
                val profile = profiles.get(id)
                when {
                    profile == null -> uiState.copy(error = appString(R.string.wizard_this_profile_no_longer_exists))
                    profile.locked -> uiState.copy(error = appString(R.string.wizard_your_organization_manages_this_profile_so))
                    else -> editState(profile).let { it.copy(editStart = it.step) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                uiState.copy(error = appString(R.string.wizard_could_not_open_the_profile, e.message))
            }
        }
    }

    /** The wizard filled from a saved profile, on the step that shows its settings. */
    private suspend fun editState(profile: Profile): WizardUiState {
        val values = profile.settings.secretRefs().associateWith { secrets.get(it) ?: error(appString(R.string.wizard_one_of_its_saved_secrets_is)) }
        val base = WizardUiState(protocol = profile.protocol, name = profile.name, editing = profile)
        return when (val s = profile.settings) {
            is ProtocolSettings.WireGuard -> {
                val conf = WireGuardConf(
                    privateKey = values.getValue(s.privateKeyRef),
                    addresses = s.addresses,
                    dnsServers = profile.network.dnsServers,
                    searchDomains = profile.network.searchDomains,
                    listenPort = s.listenPort,
                    mtu = profile.network.mtu,
                    peers = s.peers.map {
                        WireGuardConf.Peer(it.publicKey, it.presharedKeyRef?.let(values::getValue), it.endpoint, it.allowedIps, it.persistentKeepalive)
                    },
                )
                // The manual form has one peer; a profile with more can be renamed or replaced by a new file.
                val peer = conf.peers.singleOrNull()
                confFromManual = peer != null
                if (peer == null) {
                    base.copy(step = WizardStep.NAME, conf = conf)
                } else {
                    base.copy(
                        step = WizardStep.MANUAL,
                        conf = conf,
                        manual = ManualForm(
                            privateKey = conf.privateKey,
                            publicKey = keys.publicKey(conf.privateKey),
                            addresses = conf.addresses.joinToString(", "),
                            dns = (conf.dnsServers + conf.searchDomains).joinToString(", "),
                            peerPublicKey = peer.publicKey,
                            presharedKey = peer.presharedKey.orEmpty(),
                            endpoint = peer.endpoint,
                            allowedIps = peer.allowedIps.joinToString(", "),
                            keepalive = peer.persistentKeepalive?.toString().orEmpty(),
                        ),
                    )
                }
            }
            is ProtocolSettings.OpenVpn -> {
                // The secret inline blocks were split off at import; parsing them back gives the same config.
                val text = listOfNotNull(s.ovpnConfig, s.keyMaterialRef?.let(values::getValue)).joinToString("\n")
                val config = OvpnParser.parse(text).getOrThrow()
                base.copy(
                    step = WizardStep.NAME,
                    ovpn = OvpnForm(
                        config = config,
                        username = s.usernameRef?.let(values::getValue).orEmpty(),
                        password = s.passwordRef?.let(values::getValue).orEmpty(),
                        keyPassword = s.keyPasswordRef?.let(values::getValue).orEmpty(),
                        certAlias = s.clientCert?.keyChainAlias,
                    ),
                )
            }
            is ProtocolSettings.Ikev2 -> {
                val caLabel = (s.serverCa as? ProtocolSettings.Ikev2.ServerCa.Pem)?.let { runCatching { toPem(it.pem.toByteArray()).second }.getOrNull() }
                base.copy(step = WizardStep.MANUAL, ikev2 = Ikev2Form.from(s, profile.network, caLabel, values))
            }
            is ProtocolSettings.Netbird, is ProtocolSettings.Tailscale -> base.copy(
                step = WizardStep.MANUAL,
                mesh = MeshForm.from(s, s.joinKeyRef?.let(values::getValue))!!,
            )
            is ProtocolSettings.Zerotier -> base.copy(step = WizardStep.MANUAL, zerotier = ZerotierForm.from(s))
            is ProtocolSettings.SslVpn -> base.copy(
                step = WizardStep.MANUAL,
                sslVpn = SslVpnForm(
                    flavor = s.flavor,
                    server = s.server,
                    group = s.group.orEmpty(),
                    username = s.usernameRef?.let(values::getValue).orEmpty(),
                    password = s.passwordRef?.let(values::getValue).orEmpty(),
                    serverCertPin = s.serverCertPin.orEmpty(),
                    pkcs12 = s.clientPkcs12Ref?.let { java.util.Base64.getDecoder().decode(values.getValue(it)) },
                    pkcs12Name = if (s.clientPkcs12Ref != null) appString(R.string.wizard_the_saved_certificate) else "",
                    pkcs12Password = s.clientPkcs12PasswordRef?.let(values::getValue).orEmpty(),
                ),
            )
        }
    }

    /** False when already on the first step: the caller leaves the wizard. */
    fun back(): Boolean {
        if (uiState.saving || uiState.servers.importing) return true
        if (uiState.proton.captchaUrl != null) {
            protonCaptchaSolved(null)
            return true
        }
        if (uiState.step == WizardStep.MANUAL && Mesh.of(uiState.protocol) != null) {
            if (uiState.meshSignIn is MeshSignInState.Waiting) {
                cancelMeshSignIn()
                return true
            }
            if (uiState.mesh.manual && uiState.editing == null) {
                uiState = uiState.copy(mesh = uiState.mesh.copy(manual = false), error = null)
                return true
            }
        }
        // Editing: Back on the step the edit opened on returns to Home; the file choice
        // ("Replace the configuration") goes back to that step.
        if (uiState.editing != null) {
            val start = uiState.editStart
            if (!uiState.ready || start == null || uiState.step == start) return false
            if (uiState.step == WizardStep.SOURCE) {
                uiState = uiState.copy(step = start, error = null)
                return true
            }
        }
        val previous = when (uiState.step) {
            WizardStep.PROTOCOL -> return false
            WizardStep.SOURCE -> WizardStep.PROTOCOL
            WizardStep.MANUAL -> if (uiState.protocol.formOnly) WizardStep.PROTOCOL else WizardStep.SOURCE
            WizardStep.PROVIDER -> WizardStep.SOURCE
            WizardStep.NAME -> when {
                uiState.protocol == Protocol.IKEV2 || uiState.protocol.formOnly -> WizardStep.MANUAL
                confFromManual && uiState.protocol == Protocol.WIREGUARD -> WizardStep.MANUAL
                else -> WizardStep.SOURCE
            }
        }
        // Editing never goes back to choosing the protocol.
        if (uiState.editing != null && previous == WizardStep.PROTOCOL) return false
        uiState = uiState.copy(step = previous, error = null)
        return true
    }

    /** Editing: a new file, QR code or form instead of the loaded configuration. */
    fun replaceConfiguration() {
        if (uiState.editing != null && !uiState.protocol.formOnly) uiState = uiState.copy(step = WizardStep.SOURCE, error = null)
    }

    fun pickProtocol(protocol: Protocol) {
        if (protocol in SUPPORTED && policy.value.allows(protocol)) {
            // SSL VPN and the mesh VPNs have no profile file format: straight to the form.
            val step = if (protocol.formOnly) WizardStep.MANUAL else WizardStep.SOURCE
            val mesh = Mesh.of(protocol)?.takeIf { it != uiState.mesh.mesh }?.let { MeshForm(it) } ?: uiState.mesh
            uiState = uiState.copy(step = step, protocol = protocol, mesh = mesh, error = null)
        }
    }

    fun updateOvpn(transform: (OvpnForm) -> OvpnForm) {
        uiState.ovpn?.let { uiState = uiState.copy(ovpn = transform(it)) }
    }

    fun updateIkev2(transform: (Ikev2Form) -> Ikev2Form) {
        uiState = uiState.copy(ikev2 = transform(uiState.ikev2))
    }

    /** The CA certificate to trust, from a PEM or DER file. */
    fun importCa(resolver: ContentResolver, uri: Uri) {
        viewModelScope.launch {
            val pem = withContext(Dispatchers.IO) { runCatching { toPem(resolver.read(uri).second) } }
            pem.fold(
                onSuccess = { (text, label) ->
                    uiState = uiState.copy(ikev2 = uiState.ikev2.copy(caPem = text, caLabel = label), error = null)
                },
                onFailure = { uiState = uiState.copy(error = appString(R.string.wizard_this_is_not_a_certificate_file, it.message)) },
            )
        }
    }

    fun submitIkev2() {
        val form = uiState.ikev2
        form.missing?.let {
            uiState = uiState.copy(error = it)
            return
        }
        val name = uiState.name.ifBlank { form.suggestedName ?: form.server.trim() }
        uiState = uiState.copy(step = WizardStep.NAME, name = name, error = null)
    }

    /** A client certificate with its key for SSL VPN (PKCS#12, .p12 or .pfx). */
    fun importSslVpnCertificate(resolver: ContentResolver, uri: Uri) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { resolver.read(uri) } }.fold(
                onSuccess = { (name, bytes) ->
                    uiState = uiState.copy(sslVpn = uiState.sslVpn.copy(pkcs12 = bytes, pkcs12Name = name ?: appString(R.string.wizard_the_certificate_file)), error = null)
                },
                onFailure = { uiState = uiState.copy(error = appString(R.string.wizard_the_file_could_not_be_read, it.message)) },
            )
        }
    }

    fun updateSslVpn(transform: (SslVpnForm) -> SslVpnForm) {
        uiState = uiState.copy(sslVpn = transform(uiState.sslVpn))
    }

    fun updateMesh(transform: (MeshForm) -> MeshForm) {
        uiState = uiState.copy(mesh = transform(uiState.mesh))
    }

    fun submitMesh() {
        val form = uiState.mesh
        form.missing?.let {
            uiState = uiState.copy(error = it)
            return
        }
        uiState = uiState.copy(step = WizardStep.NAME, name = uiState.name.ifBlank { form.suggestedName }, error = null)
    }

    /** The browser sign-in to the form's server; on success the name step, then save keeps the identity. */
    fun signInMesh() {
        val form = uiState.mesh
        val signIn = deviceSignIns[form.mesh.protocol] ?: return
        form.missing?.let {
            uiState = uiState.copy(error = it)
            return
        }
        signInJob?.cancel()
        uiState = uiState.copy(meshSignIn = MeshSignInState.Waiting(null), error = null)
        signInJob = viewModelScope.launch {
            try {
                val token = signIn.signIn(form.server, form.deviceName) { url ->
                    viewModelScope.launch {
                        if (uiState.meshSignIn is MeshSignInState.Waiting) uiState = uiState.copy(meshSignIn = MeshSignInState.Waiting(url))
                    }
                }
                pendingIdentity?.let { (engine, old) -> withContext(Dispatchers.IO) { EngineFiles.discard(context, engine, old) } }
                pendingIdentity = form.mesh.files to token
                signedIn.tryEmit(Unit)
                uiState = uiState.copy(
                    meshSignIn = MeshSignInState.Idle,
                    step = WizardStep.NAME,
                    name = uiState.name.ifBlank { form.suggestedName },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                uiState = uiState.copy(meshSignIn = MeshSignInState.Idle, error = e.message ?: appString(R.string.wizard_the_sign_in_failed))
            }
        }
    }

    fun cancelMeshSignIn() {
        signInJob?.cancel()
        signInJob = null
        uiState = uiState.copy(meshSignIn = MeshSignInState.Idle)
    }

    override fun onCleared() {
        pendingIdentity?.let { (engine, token) -> EngineFiles.discard(context, engine, token) }
        endProtonSession()
    }

    fun updateZerotier(transform: (ZerotierForm) -> ZerotierForm) {
        uiState = uiState.copy(zerotier = transform(uiState.zerotier))
    }

    fun submitZerotier() {
        val form = uiState.zerotier
        form.missing?.let {
            uiState = uiState.copy(error = it)
            return
        }
        uiState = uiState.copy(step = WizardStep.NAME, name = uiState.name.ifBlank { form.suggestedName }, error = null)
    }

    fun submitSslVpn() {
        val form = uiState.sslVpn
        form.missing?.let {
            uiState = uiState.copy(error = it)
            return
        }
        uiState = uiState.copy(step = WizardStep.NAME, name = uiState.name.ifBlank { form.suggestedName }, error = null)
    }

    /** Servers from a provider account: Mullvad's list loads at once, Proton's after the sign-in. */
    fun openProvider(provider: ServerProvider) {
        val fresh = provider != uiState.provider
        uiState = uiState.copy(
            step = WizardStep.PROVIDER,
            provider = provider,
            servers = if (fresh) ServerPicker() else uiState.servers,
            error = null,
        )
        val servers = uiState.servers
        val ready = provider == ServerProvider.MULLVAD || protonSession != null
        if (ready && servers.countries.isEmpty() && !servers.loading) loadServers()
    }

    fun loadServers() {
        val provider = uiState.provider
        val session = protonSession
        if (provider == ServerProvider.PROTON && session == null) return
        uiState = uiState.copy(servers = uiState.servers.copy(loading = true, loadError = null))
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    when (provider) {
                        ServerProvider.MULLVAD -> Mullvad.fetchRelays()
                        ServerProvider.PROTON -> Proton.servers(session!!, Proton.maxTier(session))
                    }
                }
            }
            if (uiState.provider != provider) return@launch
            val picker = uiState.servers
            uiState = uiState.copy(
                servers = result.fold(
                    onSuccess = { picker.copy(loading = false, countries = it) },
                    onFailure = { picker.copy(loading = false, loadError = appString(R.string.wizard_servers_load_failed, it.message ?: it.javaClass.simpleName)) },
                ),
            )
        }
    }

    fun updateServers(transform: (ServerPicker) -> ServerPicker) {
        uiState = uiState.copy(servers = transform(uiState.servers))
    }

    fun setMullvadAccount(account: String) {
        uiState = uiState.copy(mullvadAccount = account)
    }

    fun updateProton(transform: (ProtonForm) -> ProtonForm) {
        uiState = uiState.copy(proton = transform(uiState.proton))
    }

    /** SRP sign-in; Proton may ask for a CAPTCHA ([protonCaptchaSolved]) or a 2FA code ([submitProtonCode]). */
    fun signInProton(humanToken: String? = null) {
        val form = uiState.proton
        if (form.busy) return
        if (form.username.isBlank() || form.password.isEmpty()) {
            uiState = uiState.copy(error = appString(R.string.wizard_proton_enter_credentials))
            return
        }
        uiState = uiState.copy(proton = form.copy(busy = true, captchaUrl = null, failure = null), error = null)
        protonJob = viewModelScope.launch {
            try {
                when (val login = withContext(Dispatchers.IO) { Proton.login(form.username.trim(), form.password, humanToken) }) {
                    is Proton.Login.Captcha -> uiState = uiState.copy(proton = uiState.proton.copy(busy = false, captchaUrl = login.url))
                    is Proton.Login.TwoFactor -> {
                        protonSession = login.session
                        uiState = uiState.copy(proton = uiState.proton.copy(busy = false, password = "", phase = ProtonForm.Phase.CODE))
                    }
                    is Proton.Login.Done -> protonSignedIn(login.session)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                uiState = uiState.copy(proton = uiState.proton.copy(busy = false, failure = protonMessage(e)), error = appString(R.string.wizard_proton_connection_failed))
            }
        }
    }

    /** What the CAPTCHA page gave; null when the user closed it. */
    fun protonCaptchaSolved(token: String?) {
        uiState = uiState.copy(proton = uiState.proton.copy(captchaUrl = null))
        if (token != null) signInProton(token)
    }

    fun submitProtonCode() {
        val form = uiState.proton
        val session = protonSession ?: return
        if (form.busy) return
        if (form.code.isBlank()) {
            uiState = uiState.copy(error = appString(R.string.wizard_proton_enter_code))
            return
        }
        uiState = uiState.copy(proton = form.copy(busy = true, failure = null), error = null)
        protonJob = viewModelScope.launch {
            try {
                protonSignedIn(withContext(Dispatchers.IO) { Proton.twoFactor(session, form.code) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                uiState = uiState.copy(proton = uiState.proton.copy(busy = false, code = "", failure = protonMessage(e)), error = appString(R.string.wizard_proton_connection_failed))
            }
        }
    }

    /** Starts over with another account; the old session ends. */
    fun signOutProton() {
        protonJob?.cancel()
        endProtonSession()
        uiState = uiState.copy(proton = ProtonForm(netShield = uiState.proton.netShield), servers = ServerPicker(), error = null)
    }

    private fun protonSignedIn(session: Proton.Session) {
        protonSession = session
        // The password is not needed any more: the session token stands for it until the import.
        uiState = uiState.copy(proton = uiState.proton.copy(busy = false, password = "", code = "", phase = ProtonForm.Phase.SIGNED_IN))
        loadServers()
    }

    private fun protonMessage(e: Exception) = if (e is ProtonError) appString(R.string.wizard_proton_refused, e.message)
    else appString(R.string.wizard_proton_failed, e.message ?: e.javaClass.simpleName)

    private fun endProtonSession() {
        protonSession?.let { session -> Thread { Proton.logout(session) }.start() }
        protonSession = null
    }

    /** Each ticked server becomes a WireGuard profile; the provider's import chooses the key. */
    fun importServers() {
        val state = uiState
        val picker = state.servers
        if (picker.importing) return
        val chosen = picker.chosen
        val account = Mullvad.accountNumber(state.mullvadAccount)
        val problem = when {
            state.provider == ServerProvider.MULLVAD && account == null -> appString(R.string.wizard_mullvad_bad_account)
            state.provider == ServerProvider.PROTON && protonSession == null -> appString(R.string.wizard_proton_enter_credentials)
            chosen.isEmpty() -> appString(R.string.wizard_mullvad_none_selected)
            chosen.size > ServerPicker.MAX_IMPORT -> appString(R.string.wizard_mullvad_too_many, ServerPicker.MAX_IMPORT)
            !policy.value.allowUserProfiles || !policy.value.allows(Protocol.WIREGUARD) -> appString(R.string.wizard_org_no_adding)
            else -> null
        }
        if (problem != null) {
            uiState = uiState.copy(error = problem)
            return
        }
        uiState = uiState.copy(servers = picker.copy(importing = true), error = null)
        viewModelScope.launch {
            try {
                val confs: List<String> = when (state.provider) {
                    ServerProvider.MULLVAD -> {
                        val reused = reusableKey(picker.countries)
                        val (privateKey, addresses) = withContext(Dispatchers.IO) { registerMullvad(account!!, reused) }
                        chosen.map { (_, relay) -> Mullvad.conf(relay, privateKey, addresses) }
                    }
                    ServerProvider.PROTON -> {
                        val keys = ProtonKeys.generate()
                        withContext(Dispatchers.IO) {
                            Proton.certify(protonSession!!, keys, protonDeviceName(), state.proton.netShield)
                        }
                        chosen.map { (_, relay) -> Proton.conf(relay, keys.wireGuardPrivateKey) }
                    }
                }
                val taken = (profiles.observeAll().first().map { it.name } + groups.observeAll().first().map { it.name })
                    .mapTo(HashSet(), ::nameKey)
                val created = chosen.zip(confs).map { (pair, text) ->
                    val conf = WireGuardConfParser.parse(text).getOrThrow()
                    conf.toProfile(ServerPicker.profileName(pair.first, pair.second, taken))
                }
                created.forEach { profiles.upsert(it) }
                // As for a single new profile: the default only while nothing runs and switching is allowed.
                if (connectionManager.state.value.isIdle() && policy.value.allowProfileSwitch) {
                    settings.setDefaultTarget(ConnectTarget.Single(created.first().id))
                }
                if (state.provider == ServerProvider.PROTON) endProtonSession()
                uiState = uiState.copy(saved = WizardUiState.Saved(created.first().id, connect = false))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = when {
                    e is MullvadRefused -> appString(R.string.wizard_mullvad_refused, e.message)
                    state.provider == ServerProvider.PROTON -> protonMessage(e)
                    else -> appString(R.string.wizard_mullvad_failed, e.message ?: e.javaClass.simpleName)
                }
                uiState = uiState.copy(servers = uiState.servers.copy(importing = false), error = message)
            }
        }
    }

    /** Proton lists it under its WireGuard configurations, where it can be revoked. */
    private fun protonDeviceName() =
        "Pathfinder VPN ${java.time.LocalDate.now()}"

    /** The private key of a user profile for one of these servers (Mullvad), if there is one. */
    private suspend fun reusableKey(countries: List<ServerCountry>): String? {
        val relayKeys = countries.flatMapTo(HashSet()) { country -> country.relays.map { it.publicKey } }
        return profiles.observeAll().first().asSequence()
            .filter { it.source == ProfileSource.USER }
            .mapNotNull { it.settings as? ProtocolSettings.WireGuard }
            .filter { s -> s.peers.any { it.publicKey in relayKeys } }
            .firstNotNullOfOrNull { secrets.get(it.privateKeyRef) }
    }

    /** Blocking. The reused key may be another account's: then a new one. */
    private fun registerMullvad(account: String, reused: String?): Pair<String, List<String>> {
        reused?.let(keys::publicKey)?.let { publicKey ->
            try {
                return reused to Mullvad.register(account, publicKey)
            } catch (_: MullvadRefused) {
            }
        }
        val privateKey = keys.generatePrivateKey()
        val publicKey = keys.publicKey(privateKey) ?: error("no public key")
        return privateKey to Mullvad.register(account, publicKey)
    }

    fun openManual() {
        uiState = uiState.copy(step = WizardStep.MANUAL, error = null)
    }

    fun importFile(resolver: ContentResolver, uri: Uri) {
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) { runCatching { resolver.read(uri) } }
            file.fold(
                onSuccess = { (name, bytes) ->
                    val suggested = name?.substringBeforeLast('.')
                    val text = String(bytes)
                    when (uiState.protocol) {
                        Protocol.OPENVPN -> acceptOvpn(text, suggested)
                        Protocol.IKEV2 -> acceptSswan(text)
                        else -> accept(text, suggested, fromManual = false)
                    }
                },
                onFailure = { uiState = uiState.copy(error = appString(R.string.wizard_could_not_read_the_file, it.message)) },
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
            // Not on the form: an edited profile keeps them.
            uiState.conf?.takeIf { uiState.editing != null }?.let { old ->
                old.mtu?.let { appendLine("MTU = $it") }
                old.listenPort?.let { appendLine("ListenPort = $it") }
            }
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
        if (state.saving || state.name.isBlank()) return
        val form = state.ovpn.takeIf { state.protocol == Protocol.OPENVPN }
        val conf = state.conf.takeIf { state.protocol == Protocol.WIREGUARD }
        val ikev2 = state.ikev2.takeIf { state.protocol == Protocol.IKEV2 }
        val sslVpn = state.sslVpn.takeIf { state.protocol == Protocol.SSL_VPN }
        val zerotier = state.zerotier.takeIf { state.protocol == Protocol.ZEROTIER }
        val mesh = state.mesh.takeIf { it.mesh.protocol == state.protocol }
        if (form == null && conf == null && ikev2 == null && sslVpn == null && mesh == null && zerotier == null) return
        (form?.missing ?: ikev2?.missing ?: sslVpn?.missing ?: mesh?.missing ?: zerotier?.missing)?.let {
            uiState = state.copy(error = it)
            return
        }
        // The MDM can change the policy while the wizard is open.
        val original = state.editing
        if (!policy.value.allowUserProfiles || !policy.value.allows(state.protocol)) {
            uiState = state.copy(error = if (original == null) appString(R.string.wizard_org_no_adding) else appString(R.string.wizard_org_no_changing))
            return
        }
        // A running session may read the old secrets again when it reconnects.
        if (original != null && !connectionManager.state.value.isIdle()) {
            uiState = state.copy(error = appString(R.string.wizard_disconnect_first_to_save_changes_to))
            return
        }
        uiState = state.copy(saving = true, error = null)
        viewModelScope.launch {
            try {
                val name = state.name.trim()
                // Names are unique across profiles and groups (a default connection may be given by name).
                if (nameOwner(name, profiles.observeAll().first(), groups.observeAll().first(), exceptProfileId = original?.id) != null) {
                    uiState = uiState.copy(saving = false, error = appString(R.string.wizard_name_taken, name))
                    return@launch
                }
                val created = form?.toProfile(name) ?: ikev2?.toProfile(name) ?: sslVpn?.toProfile(name) ?: mesh?.toProfile(name)
                    ?: zerotier?.toProfile(name) ?: conf!!.toProfile(name)
                val profile = if (original == null) created else created.copy(
                    id = original.id,
                    source = original.source,
                    enabled = original.enabled,
                    // Split tunneling and the relay are edited on their own screens; WireGuard files
                    // also carry DNS and MTU.
                    network = when (state.protocol) {
                        Protocol.WIREGUARD -> original.network.copy(
                            dnsServers = created.network.dnsServers,
                            searchDomains = created.network.searchDomains,
                            mtu = created.network.mtu,
                        )
                        Protocol.IKEV2 -> created.network.copy(transport = original.network.transport)
                        else -> original.network
                    },
                )
                profiles.upsert(profile)
                // The identity from the wizard's sign-in becomes this profile's.
                if (mesh != null) pendingIdentity?.takeIf { it.first == mesh.mesh.files }?.let { (engine, token) ->
                    withContext(Dispatchers.IO) { EngineFiles.adopt(context, engine, token, profile.id) }
                    pendingIdentity = null
                }
                if (original == null) {
                    // The default is what Home outlines and what always-on and the tile connect:
                    // a new profile takes it only while nothing runs and switching is allowed.
                    if (connectionManager.state.value.isIdle() && policy.value.allowProfileSwitch) {
                        settings.setDefaultTarget(ConnectTarget.Single(profile.id))
                    }
                } else {
                    // The new values were stored under new references.
                    original.settings.secretRefs().forEach { secrets.delete(it) }
                }
                uiState = uiState.copy(saved = WizardUiState.Saved(profile.id, state.connectAfterSave && canConnectNow.value))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                uiState = uiState.copy(saving = false, error = appString(R.string.wizard_could_not_save_the_profile, e.message))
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

    private fun acceptOvpn(text: String, suggestedName: String?) {
        OvpnParser.parse(text).fold(
            onSuccess = { config ->
                uiState = uiState.copy(step = WizardStep.NAME, ovpn = OvpnForm(config), name = suggestedName ?: uiState.name, error = null)
            },
            onFailure = { uiState = uiState.copy(error = it.message) },
        )
    }

    private fun acceptSswan(text: String) {
        SswanParser.parse(text).fold(
            onSuccess = { profile ->
                val label = profile.caPem?.let { runCatching { toPem(it.toByteArray()).second }.getOrNull() }
                uiState = if (profile.caPem != null && label == null) {
                    uiState.copy(error = appString(R.string.wizard_the_profile_s_server_certificate_remote))
                } else {
                    uiState.copy(step = WizardStep.MANUAL, ikev2 = Ikev2Form.from(profile, label), error = null)
                }
            },
            onFailure = { uiState = uiState.copy(error = it.message) },
        )
    }

    private suspend fun Ikev2Form.toProfile(name: String) = Profile(
        id = UUID.randomUUID().toString(),
        name = name,
        protocol = Protocol.IKEV2,
        source = ProfileSource.USER,
        locked = false,
        network = network,
        settings = toSettings { secrets.put(it) },
        updatedAt = Instant.now(),
    )

    private fun ZerotierForm.toProfile(name: String) = Profile(
        id = UUID.randomUUID().toString(),
        name = name,
        protocol = Protocol.ZEROTIER,
        source = ProfileSource.USER,
        locked = false,
        network = NetworkOptions(),
        settings = toSettings(),
        updatedAt = Instant.now(),
    )

    private suspend fun SslVpnForm.toProfile(name: String) = Profile(
        id = UUID.randomUUID().toString(),
        name = name,
        protocol = Protocol.SSL_VPN,
        source = ProfileSource.USER,
        locked = false,
        network = NetworkOptions(),
        settings = toSettings { secrets.put(it) },
        updatedAt = Instant.now(),
    )

    private suspend fun MeshForm.toProfile(name: String) = Profile(
        id = UUID.randomUUID().toString(),
        name = name,
        protocol = mesh.protocol,
        source = ProfileSource.USER,
        locked = false,
        network = NetworkOptions(),
        settings = toSettings { secrets.put(it) },
        updatedAt = Instant.now(),
    )

    private suspend fun OvpnForm.toProfile(name: String) = Profile(
        id = UUID.randomUUID().toString(),
        name = name,
        protocol = Protocol.OPENVPN,
        source = ProfileSource.USER,
        locked = false,
        network = NetworkOptions(),
        settings = ProtocolSettings.OpenVpn(
            ovpnConfig = config.config,
            usernameRef = if (config.needsCredentials) secrets.put(username.trim()) else null,
            passwordRef = if (config.needsCredentials) secrets.put(password) else null,
            clientCert = certAlias?.let(::CertRef),
            keyMaterialRef = config.keyMaterial?.let { secrets.put(it) },
            keyPasswordRef = keyPassword.takeIf { config.keyEncrypted }?.let { secrets.put(it) },
        ),
        updatedAt = Instant.now(),
    )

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

private val SUPPORTED = setOf(Protocol.WIREGUARD, Protocol.OPENVPN, Protocol.IKEV2, Protocol.SSL_VPN, Protocol.NETBIRD, Protocol.TAILSCALE, Protocol.ZEROTIER)

/** No profile file to import: the wizard goes straight to the form. */
internal val Protocol.formOnly get() = this == Protocol.SSL_VPN || this == Protocol.ZEROTIER || Mesh.of(this) != null

/** PEM text and subject of the first certificate in a PEM or DER file. */
private fun toPem(bytes: ByteArray): Pair<String, String> {
    val cert = CertificateFactory.getInstance("X.509").generateCertificate(bytes.inputStream()) as X509Certificate
    val pem = "-----BEGIN CERTIFICATE-----\n" +
        Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(cert.encoded) +
        "\n-----END CERTIFICATE-----"
    return pem to cert.subjectX500Principal.name
}

/** A .ovpn with inline certificates and a PKCS#12 bundle stays well below this. */
private const val MAX_CONF_BYTES = 256 * 1024

/** Display name and content of a picked document. The picker is unfiltered, so the size is capped. */
private fun ContentResolver.read(uri: Uri): Pair<String?, ByteArray> {
    val name = query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
    val buffer = ByteArray(MAX_CONF_BYTES + 1)
    var size = 0
    (openInputStream(uri) ?: error(appString(R.string.wizard_the_file_could_not_be_opened))).use { input ->
        while (size < buffer.size) {
            val read = input.read(buffer, size, buffer.size - size)
            if (read < 0) break
            size += read
        }
    }
    check(size <= MAX_CONF_BYTES) { appString(R.string.wizard_it_is_too_large_to_be) }
    return name to buffer.copyOf(size)
}

/** The mesh VPN's folder in [EngineFiles]. */
private val Mesh.files get() = name.lowercase()
