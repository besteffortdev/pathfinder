package com.example.pathfinder_vpn.feature.wizard

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.VpnService
import android.security.KeyChain
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import com.example.pathfinder_vpn.core.designsystem.PathfinderTopBar
import com.example.pathfinder_vpn.core.designsystem.closeBrowserPages
import com.example.pathfinder_vpn.core.designsystem.SecureScreen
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
import com.example.pathfinder_vpn.config.parsers.WireGuardConf
import com.example.pathfinder_vpn.core.model.ManagedPolicy
import com.example.pathfinder_vpn.core.certs.chooseAlias
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.core.model.label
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
                title = { Text(if (state.editing != null) "Edit ${state.editing.name}" else state.step.title(state.protocol), maxLines = 1) },
                navigationIcon = { TextButton(onClick = goBack) { Text("Back") } },
            )
        },
    ) { padding ->
        Column(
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
                        Text("OpenVPN profiles come from a .ovpn file, from your VPN provider or administrator.")
                        Button(onClick = { filePicker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) { Text("Import a .ovpn file") }
                    }
                    Protocol.IKEV2 -> {
                        Text("Enter the server and sign-in details, or import a strongSwan profile.")
                        Button(onClick = viewModel::openManual, modifier = Modifier.fillMaxWidth()) { Text("Enter the settings") }
                        OutlinedButton(onClick = { filePicker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) { Text("Import a .sswan file") }
                    }
                    else -> SourceStep(
                        onFile = { filePicker.launch(arrayOf("*/*")) },
                        onScan = { scanner.launch(scanOptions()) },
                        onManual = viewModel::openManual,
                    )
                }
                WizardStep.MANUAL -> if (state.protocol == Protocol.NETBIRD) {
                    NetbirdStep(
                        form = state.netbird,
                        signIn = state.netbirdSignIn,
                        editing = state.editing != null,
                        onChange = viewModel::updateNetbird,
                        onSignIn = viewModel::signInNetbird,
                        onCancelSignIn = viewModel::cancelNetbirdSignIn,
                        onNext = viewModel::submitNetbird,
                    )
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
            }
        }
    }
}

private fun scanOptions() = ScanOptions()
    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
    .setPrompt("Scan a WireGuard QR code")
    .setBeepEnabled(false)
    .setOrientationLocked(false)

private fun WizardStep.title(protocol: Protocol) = when (this) {
    WizardStep.PROTOCOL -> "New profile"
    WizardStep.SOURCE -> protocol.label()
    WizardStep.MANUAL -> "${protocol.label()} settings"
    WizardStep.NAME -> "Name the profile"
}

@Composable
private fun ProtocolStep(policy: ManagedPolicy, onPick: (Protocol) -> Unit) {
    if (!policy.allowUserProfiles) {
        Text("Your organization does not allow adding profiles.")
        return
    }
    Text("Which kind of VPN?")
    for (protocol in listOf(Protocol.WIREGUARD, Protocol.OPENVPN, Protocol.IKEV2, Protocol.SSL_VPN, Protocol.NETBIRD)) {
        val allowed = policy.allows(protocol)
        val label = when (protocol) {
            Protocol.IKEV2 -> "IPsec / IKEv2"
            Protocol.SSL_VPN -> "SSL VPN (AnyConnect, Fortinet, GlobalProtect…)"
            Protocol.NETBIRD -> "NetBird (mesh network)"
            else -> protocol.label()
        }
        Button(onClick = { onPick(protocol) }, enabled = allowed, modifier = Modifier.fillMaxWidth()) {
            ProtocolLogo(protocol, enabled = allowed)
            Spacer(Modifier.width(12.dp))
            Text(if (allowed) label else "$label (not allowed by your organization)", modifier = Modifier.weight(1f))
        }
    }
}

/** Servers, then only the fields this .ovpn needs: credentials, key passphrase, device certificate. */
@Composable
private fun OvpnSection(form: OvpnForm, onChange: ((OvpnForm) -> OvpnForm) -> Unit, onChooseCert: () -> Unit) {
    val config = form.config
    Text(
        config.remotes.joinToString("\n") { "Server: ${it.host}:${it.port} (${it.proto.uppercase()})" },
        style = MaterialTheme.typography.bodySmall,
    )
    config.warnings.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
    if (config.needsCredentials) {
        Field("Username", form.username, { v -> onChange { it.copy(username = v) } }, KeyboardType.Text)
        Field("Password", form.password, { v -> onChange { it.copy(password = v) } }, KeyboardType.Password, secret = true)
    }
    if (config.keyEncrypted) {
        Field("Private key passphrase", form.keyPassword, { v -> onChange { it.copy(keyPassword = v) } }, KeyboardType.Password, secret = true)
    }
    if (!config.hasClientCert) {
        val label = if (config.needsCertificate) "Client certificate" else "Client certificate (optional)"
        Text("$label: ${form.certAlias ?: "none"}", style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onClick = onChooseCert) { Text(if (form.certAlias == null) "Choose a certificate" else "Choose another") }
    }
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun SourceStep(onFile: () -> Unit, onScan: () -> Unit, onManual: () -> Unit) {
    Text("Where is the configuration?")
    Button(onClick = onFile, modifier = Modifier.fillMaxWidth()) { Text("Import a .conf file") }
    Button(onClick = onScan, modifier = Modifier.fillMaxWidth()) { Text("Scan a QR code") }
    OutlinedButton(onClick = onManual, modifier = Modifier.fillMaxWidth()) { Text("Enter it manually") }
}

@Composable
private fun ManualStep(
    form: ManualForm,
    onChange: ((ManualForm) -> ManualForm) -> Unit,
    onGenerate: () -> Unit,
    onNext: () -> Unit,
) {
    Text("This device", style = MaterialTheme.typography.titleMedium)
    Field("Private key", form.privateKey, { v -> onChange { it.copy(privateKey = v) } }, KeyboardType.Password)
    OutlinedButton(onClick = onGenerate) { Text("Generate key pair") }
    form.publicKey?.let { Text("Public key (give it to the server admin): $it", style = MaterialTheme.typography.bodySmall) }
    Field("Addresses, e.g. 10.0.0.2/32", form.addresses, { v -> onChange { it.copy(addresses = v) } })
    Field("DNS servers (optional)", form.dns, { v -> onChange { it.copy(dns = v) } })

    Text("Server", style = MaterialTheme.typography.titleMedium)
    Field("Public key", form.peerPublicKey, { v -> onChange { it.copy(peerPublicKey = v) } })
    Field("Preshared key (optional)", form.presharedKey, { v -> onChange { it.copy(presharedKey = v) } }, KeyboardType.Password)
    Field("Endpoint, e.g. vpn.example.com:51820", form.endpoint, { v -> onChange { it.copy(endpoint = v) } })
    Field("Allowed IPs", form.allowedIps, { v -> onChange { it.copy(allowedIps = v) } })
    Field("Persistent keepalive, seconds (optional)", form.keepalive, { v -> onChange { it.copy(keepalive = v) } }, KeyboardType.Number)
    Button(onClick = onNext, modifier = Modifier.fillMaxWidth()) { Text("Next") }
}

@Composable
private fun NameStep(state: WizardUiState, canConnectNow: Boolean, viewModel: WizardViewModel) {
    state.conf?.takeIf { state.protocol == Protocol.WIREGUARD }?.let { Text(it.summary(), style = MaterialTheme.typography.bodySmall) }
    Field("Profile name", state.name, viewModel::setName, KeyboardType.Text)
    if (canConnectNow) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(state.connectAfterSave, role = Role.Checkbox, onValueChange = viewModel::setConnectAfterSave)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Checkbox(checked = state.connectAfterSave, onCheckedChange = null)
            Text("Connect after saving")
        }
    }
    Button(
        onClick = viewModel::save,
        enabled = state.name.isNotBlank() && !state.saving,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text("Save")
    }
}

private fun WireGuardConf.summary(): String = buildString {
    append("Address: ").append(addresses.joinToString())
    peers.forEach { append("\nServer: ").append(it.endpoint) }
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
