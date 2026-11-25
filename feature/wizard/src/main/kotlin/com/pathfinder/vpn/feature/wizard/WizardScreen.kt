package com.pathfinder.vpn.feature.wizard

import com.pathfinder.vpn.core.designsystem.appString
import androidx.compose.ui.res.stringResource
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.VpnService
import android.security.KeyChain
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.pathfinder.vpn.core.designsystem.PathfinderTopBar
import com.pathfinder.vpn.core.designsystem.closeBrowserPages
import com.pathfinder.vpn.core.designsystem.SecureScreen
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pathfinder.vpn.config.parsers.WireGuardConf
import com.pathfinder.vpn.core.model.ManagedPolicy
import com.pathfinder.vpn.core.certs.chooseAlias
import com.pathfinder.vpn.core.model.Protocol
import com.pathfinder.vpn.core.model.label
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.launch

/** The "+" flow: pick a protocol, bring a configuration (file, QR or form), name it, save. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WizardScreen(onDone: () -> Unit, viewModel: WizardViewModel = hiltViewModel()) {
    val state = viewModel.uiState
    val canConnectNow by viewModel.canConnectNow.collectAsStateWithLifecycle()
    val policy by viewModel.policy.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val goBack = { if (!viewModel.back()) onDone() }
    BackHandler(onBack = goBack)
    // Keys, passwords and QR codes: no screenshots, recordings or recents thumbnail.
    SecureScreen()
    // A sign-in finished in the browser: back to the wizard (NetBird's last page never redirects).
    LaunchedEffect(viewModel) { viewModel.signedIn.collect { context.findActivity()?.closeBrowserPages() } }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importFile(context.contentResolver, uri)
    }
    val sslCertPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importSslVpnCertificate(context.contentResolver, uri)
    }
    val caPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importCa(context.contentResolver, uri)
    }
    val chooseIkev2Cert = {
        context.findActivity()?.let { activity ->
            scope.launch {
                chooseAlias(activity, state.ikev2.certAlias)?.let { alias -> viewModel.updateIkev2 { it.copy(certAlias = alias) } }
            }
        }
    }
    // The system installer asks the user to name the certificate; the chooser then picks it.
    val pkcs12Installer = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) chooseIkev2Cert()
    }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let(viewModel::importQr)
    }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) state.saved?.let { viewModel.connect(it.profileId) }
        onDone()
    }
    LaunchedEffect(state.saved) {
        val saved = state.saved ?: return@LaunchedEffect
        val consentIntent = if (saved.connect) VpnService.prepare(context) else null
        if (consentIntent != null) {
            consent.launch(consentIntent)
        } else {
            if (saved.connect) viewModel.connect(saved.profileId)
            onDone()
        }
    }

    Scaffold(
        topBar = {
            PathfinderTopBar(
                title = { Text(if (state.editing != null) stringResource(R.string.wizard_edit, state.editing.name) else state.step.title(state.protocol, state.provider), maxLines = 1) },
                navigationIcon = { TextButton(onClick = goBack) { Text(stringResource(R.string.wizard_back)) } },
            )
        },
    ) { padding ->
        if (state.step == WizardStep.PROVIDER) {
            ServerImportStep(state, viewModel, Modifier.padding(padding))
        } else Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (state.ready) when (state.step) {
                WizardStep.PROTOCOL -> ProtocolStep(policy, viewModel::pickProtocol)
                // .conf and .ovpn have no registered MIME type, so the picker cannot be filtered.
                WizardStep.SOURCE -> when (state.protocol) {
                    Protocol.OPENVPN -> {
                        Text(stringResource(R.string.wizard_openvpn_profiles_come_from_a_ovpn))
                        Button(onClick = { filePicker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.wizard_import_a_ovpn_file)) }
                    }
                    Protocol.IKEV2 -> {
                        Text(stringResource(R.string.wizard_enter_the_server_and_sign_in))
                        Button(onClick = viewModel::openManual, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.wizard_enter_the_settings)) }
                        OutlinedButton(onClick = { filePicker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.wizard_import_a_sswan_file)) }
                    }
                    else -> SourceStep(
                        onFile = { filePicker.launch(arrayOf("*/*")) },
                        onScan = { scanner.launch(scanOptions()) },
                        onManual = viewModel::openManual,
                        // They add profiles; an edit replaces one.
                        onProvider = (viewModel::openProvider).takeIf { state.editing == null },
                    )
                }
                WizardStep.MANUAL -> if (state.mesh.mesh.protocol == state.protocol) {
                    MeshStep(
                        form = state.mesh,
                        signIn = state.meshSignIn,
                        editing = state.editing != null,
                        onChange = viewModel::updateMesh,
                        onSignIn = viewModel::signInMesh,
                        onCancelSignIn = viewModel::cancelMeshSignIn,
                        onNext = viewModel::submitMesh,
                    )
                } else if (state.protocol == Protocol.ZEROTIER) {
                    ZerotierStep(state.zerotier, viewModel::updateZerotier, viewModel::submitZerotier)
                } else if (state.protocol == Protocol.SSL_VPN) {
                    SslVpnStep(state.sslVpn, viewModel::updateSslVpn, { sslCertPicker.launch(arrayOf("application/x-pkcs12", "application/octet-stream")) }, viewModel::submitSslVpn)
                } else if (state.protocol == Protocol.IKEV2) {
                    Ikev2Step(
                        form = state.ikev2,
                        onChange = viewModel::updateIkev2,
                        onPickCa = { caPicker.launch(arrayOf("*/*")) },
                        onInstallPkcs12 = {
                            state.ikev2.pkcs12?.let { bytes ->
                                pkcs12Installer.launch(
                                    KeyChain.createInstallIntent()
                                        .putExtra(KeyChain.EXTRA_PKCS12, bytes)
                                        .putExtra(KeyChain.EXTRA_NAME, state.ikev2.suggestedName ?: state.ikev2.server),
                                )
                            }
                        },
                        onChooseCert = { chooseIkev2Cert() },
                        onNext = viewModel::submitIkev2,
                    )
                } else {
                    ManualStep(state.manual, viewModel::updateManual, viewModel::generateKeyPair, viewModel::submitManual)
                }
                WizardStep.NAME -> {
                    state.ovpn?.takeIf { state.protocol == Protocol.OPENVPN }?.let { form ->
                        OvpnSection(form, viewModel::updateOvpn) {
                            val activity = context.findActivity() ?: return@OvpnSection
                            scope.launch { chooseAlias(activity, form.certAlias)?.let { alias -> viewModel.updateOvpn { it.copy(certAlias = alias) } } }
                        }
                    }
                    NameStep(state, canConnectNow, viewModel)
                }
                WizardStep.PROVIDER -> Unit
            }
            // Back leaves an edit, so the file choice has its own way in.
            if (state.ready && state.editing != null && state.step == state.editStart && !state.protocol.formOnly) {
                TextButton(onClick = viewModel::replaceConfiguration, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.wizard_replace_configuration))
                }
            }
        }
    }
}

private fun scanOptions() = ScanOptions()
    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
    .setPrompt(appString(R.string.wizard_scan_a_wireguard_qr_code))
    .setBeepEnabled(false)
    .setOrientationLocked(false)

private fun WizardStep.title(protocol: Protocol, provider: ServerProvider) = when (this) {
    WizardStep.PROTOCOL -> appString(R.string.wizard_new_profile)
    WizardStep.SOURCE -> protocol.label()
    WizardStep.MANUAL -> appString(R.string.wizard_settings, protocol.label())
    WizardStep.NAME -> appString(R.string.wizard_name_the_profile)
    WizardStep.PROVIDER -> when (provider) {
        ServerProvider.MULLVAD -> "Mullvad"
        ServerProvider.PROTON -> "Proton VPN"
    }
}

@Composable
private fun ProtocolStep(policy: ManagedPolicy, onPick: (Protocol) -> Unit) {
    if (!policy.allowUserProfiles) {
        Text(stringResource(R.string.wizard_your_organization_does_not_allow_adding))
        return
    }
    Text(stringResource(R.string.wizard_which_kind_of_vpn))
    for (protocol in listOf(Protocol.WIREGUARD, Protocol.OPENVPN, Protocol.IKEV2, Protocol.SSL_VPN, Protocol.NETBIRD, Protocol.TAILSCALE, Protocol.ZEROTIER)) {
        val allowed = policy.allows(protocol)
        val label = when (protocol) {
            Protocol.IKEV2 -> stringResource(R.string.wizard_ipsec_ikev2)
            Protocol.SSL_VPN -> stringResource(R.string.wizard_ssl_vpn_anyconnect_fortinet_globalprotect)
            Protocol.NETBIRD -> stringResource(R.string.wizard_netbird_mesh_network)
            Protocol.TAILSCALE -> stringResource(R.string.wizard_tailscale_mesh_network_headscale)
            Protocol.ZEROTIER -> stringResource(R.string.wizard_zt_label)
            else -> protocol.label()
        }
        Button(onClick = { onPick(protocol) }, enabled = allowed, modifier = Modifier.fillMaxWidth()) {
            ProtocolLogo(protocol, enabled = allowed)
            Spacer(Modifier.width(12.dp))
            Text(if (allowed) label else stringResource(R.string.wizard_not_allowed_by_your_organization, label), modifier = Modifier.weight(1f))
        }
    }
}

/** Servers, then only the fields this .ovpn needs: credentials, key passphrase, device certificate. */
@Composable
private fun OvpnSection(form: OvpnForm, onChange: ((OvpnForm) -> OvpnForm) -> Unit, onChooseCert: () -> Unit) {
    val config = form.config
    Text(
        config.remotes.joinToString("\n") { appString(R.string.wizard_server_3, it.host, it.port, it.proto.uppercase()) },
        style = MaterialTheme.typography.bodySmall,
    )
    config.warnings.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
    if (config.needsCredentials) {
        Field(stringResource(R.string.wizard_username), form.username, { v -> onChange { it.copy(username = v) } }, KeyboardType.Text)
        Field(stringResource(R.string.wizard_password), form.password, { v -> onChange { it.copy(password = v) } }, KeyboardType.Password, secret = true)
    }
    if (config.keyEncrypted) {
        Field(stringResource(R.string.wizard_private_key_passphrase), form.keyPassword, { v -> onChange { it.copy(keyPassword = v) } }, KeyboardType.Password, secret = true)
    }
    if (!config.hasClientCert) {
        val label = if (config.needsCertificate) stringResource(R.string.wizard_client_certificate) else stringResource(R.string.wizard_client_certificate_optional)
        Text("$label: ${form.certAlias ?: "none"}", style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onClick = onChooseCert) { Text(if (form.certAlias == null) stringResource(R.string.wizard_choose_a_certificate) else stringResource(R.string.wizard_choose_another)) }
    }
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun SourceStep(onFile: () -> Unit, onScan: () -> Unit, onManual: () -> Unit, onProvider: ((ServerProvider) -> Unit)?) {
    Text(stringResource(R.string.wizard_where_is_the_configuration))
    Button(onClick = onFile, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.wizard_import_a_conf_file)) }
    Button(onClick = onScan, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.wizard_scan_a_qr_code)) }
    onProvider?.let { open ->
        ProviderButton(ServerProvider.MULLVAD, R.string.wizard_mullvad_source, open)
        ProviderButton(ServerProvider.PROTON, R.string.wizard_proton_source, open)
    }
    OutlinedButton(onClick = onManual, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.wizard_enter_it_manually)) }
}

@Composable
private fun ProviderButton(provider: ServerProvider, @androidx.annotation.StringRes label: Int, open: (ServerProvider) -> Unit) {
    OutlinedButton(onClick = { open(provider) }, modifier = Modifier.fillMaxWidth()) {
        ProviderLogo(provider)
        Spacer(Modifier.width(12.dp))
        Text(stringResource(label))
    }
}

@Composable
private fun ManualStep(
    form: ManualForm,
    onChange: ((ManualForm) -> ManualForm) -> Unit,
    onGenerate: () -> Unit,
    onNext: () -> Unit,
) {
    Text(stringResource(R.string.wizard_this_device), style = MaterialTheme.typography.titleMedium)
    Field(stringResource(R.string.wizard_private_key), form.privateKey, { v -> onChange { it.copy(privateKey = v) } }, KeyboardType.Password)
    OutlinedButton(onClick = onGenerate) { Text(stringResource(R.string.wizard_generate_key_pair)) }
    form.publicKey?.let { Text(stringResource(R.string.wizard_public_key_give_it_to_the, it), style = MaterialTheme.typography.bodySmall) }
    Field(stringResource(R.string.wizard_addresses_e_g_10_0_0), form.addresses, { v -> onChange { it.copy(addresses = v) } })
    Field(stringResource(R.string.wizard_dns_servers_optional), form.dns, { v -> onChange { it.copy(dns = v) } })

    Text(stringResource(R.string.wizard_server), style = MaterialTheme.typography.titleMedium)
    Field(stringResource(R.string.wizard_public_key), form.peerPublicKey, { v -> onChange { it.copy(peerPublicKey = v) } })
    Field(stringResource(R.string.wizard_preshared_key_optional), form.presharedKey, { v -> onChange { it.copy(presharedKey = v) } }, KeyboardType.Password)
    Field(stringResource(R.string.wizard_endpoint_e_g_vpn_example_com), form.endpoint, { v -> onChange { it.copy(endpoint = v) } })
    Field(stringResource(R.string.wizard_allowed_ips), form.allowedIps, { v -> onChange { it.copy(allowedIps = v) } })
    Field(stringResource(R.string.wizard_persistent_keepalive_seconds_optional), form.keepalive, { v -> onChange { it.copy(keepalive = v) } }, KeyboardType.Number)
    Button(onClick = onNext, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.wizard_next)) }
}

@Composable
private fun NameStep(state: WizardUiState, canConnectNow: Boolean, viewModel: WizardViewModel) {
    state.conf?.takeIf { state.protocol == Protocol.WIREGUARD }?.let { Text(it.summary(), style = MaterialTheme.typography.bodySmall) }
    Field(stringResource(R.string.wizard_profile_name), state.name, viewModel::setName, KeyboardType.Text)
    if (canConnectNow) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp).toggleable(state.connectAfterSave, role = Role.Checkbox, onValueChange = viewModel::setConnectAfterSave)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Checkbox(checked = state.connectAfterSave, onCheckedChange = null)
            Text(stringResource(R.string.wizard_connect_after_saving))
        }
    }
    Button(
        onClick = viewModel::save,
        enabled = state.name.isNotBlank() && !state.saving,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(stringResource(R.string.wizard_save))
    }
}

private fun WireGuardConf.summary(): String = buildString {
    append(appString(R.string.wizard_address)).append(addresses.joinToString())
    peers.forEach { append(appString(R.string.wizard_server_2)).append(it.endpoint) }
    if (dnsServers.isNotEmpty()) append("\nDNS: ").append(dnsServers.joinToString())
}

/** Ascii and Password both keep the keyboard from autocorrecting (or learning) keys and addresses. */
@Composable
internal fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    keyboardType: KeyboardType = KeyboardType.Ascii,
    secret: Boolean = false,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = keyboardType),
        modifier = Modifier.fillMaxWidth(),
    )
}
