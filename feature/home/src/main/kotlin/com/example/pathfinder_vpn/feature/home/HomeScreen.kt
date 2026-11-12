package com.example.pathfinder_vpn.feature.home

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.VpnService
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.pathfinder_vpn.core.certs.chooseAlias
import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.FailoverGroup
import com.example.pathfinder_vpn.core.model.ManagedPolicy
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.ProfileSource
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.SplitTunnel
import com.example.pathfinder_vpn.core.model.TunnelState
import com.example.pathfinder_vpn.core.model.label
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpenSettings: () -> Unit,
    onAddProfile: () -> Unit,
    onOpenImport: () -> Unit,
    onOpenSplitTunnel: (profileId: String) -> Unit,
    onEditGroup: (groupId: String?) -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var pendingDelete by remember { mutableStateOf<Any?>(null) }
    var signIn by remember { mutableStateOf<Profile?>(null) }
    val scope = rememberCoroutineScope()
    // The system picker also grants the app the alias, which a provisioned profile needs once.
    val chooseCertificate = { profile: Profile ->
        val activity = context.findActivity()
        val current = (profile.settings as? ProtocolSettings.OpenVpn)?.clientCert?.keyChainAlias
        if (activity != null) scope.launch { chooseAlias(activity, current)?.let { viewModel.setCertificate(profile, it) } }
    }

    // One-time VPN consent (skipped when the MDM sets the app as always-on VPN).
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) viewModel.connect()
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Pathfinder VPN") },
                actions = {
                    TextButton(onClick = onOpenImport) { Text("Import") }
                    TextButton(onClick = onOpenSettings) { Text("Settings") }
                },
            )
        },
        floatingActionButton = {
            if (state.policy.allowUserProfiles) ExtendedFloatingActionButton(onClick = onAddProfile) { Text("Add profile") }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item { Status(state, onConnect = { VpnService.prepare(context)?.let(consent::launch) ?: viewModel.connect() }, onDisconnect = viewModel::disconnect) }

            if (state.groups.isNotEmpty() || state.policy.allowUserProfiles) {
                item {
                    Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Failover groups", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        if (state.policy.allowUserProfiles && state.profiles.size > 1) {
                            TextButton(onClick = { onEditGroup(null) }) { Text("New group") }
                        }
                    }
                }
                items(state.groups, key = { "group:${it.id}" }) { group ->
                    TargetRow(
                        title = group.name,
                        subtitle = group.subtitle(state),
                        selected = state.selected == ConnectTarget.Group(group.id),
                        enabled = !state.active && state.policy.allowProfileSwitch,
                        onSelect = { viewModel.select(ConnectTarget.Group(group.id)) },
                        actions = listOfNotNull(
                            (if (group.locked) "View" else "Edit") to { onEditGroup(group.id) },
                            ("Delete" to { pendingDelete = group }).takeUnless { group.locked || state.active },
                        ),
                    )
                }
                if (state.groups.isEmpty()) {
                    item { Text("Try several profiles in order. Needs two profiles or more.", style = MaterialTheme.typography.bodySmall) }
                }
            }

            item { Text("Profiles", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp)) }
            if (state.profiles.isEmpty()) {
                item {
                    Text(
                        if (state.policy.allowUserProfiles) "No profiles yet. Tap \"Add profile\" to create one."
                        else "No profiles yet. Your organization provides them.",
                    )
                }
            }
            items(state.profiles, key = { "profile:${it.id}" }) { profile ->
                TargetRow(
                    title = profile.name,
                    subtitle = profile.subtitle(state.policy),
                    selected = state.selected == ConnectTarget.Single(profile.id),
                    enabled = !state.active && state.policy.allowProfileSwitch && state.policy.allows(profile.protocol),
                    onSelect = { viewModel.select(ConnectTarget.Single(profile.id)) },
                    actions = listOfNotNull(
                        "Split tunneling" to { onOpenSplitTunnel(profile.id) },
                        ("Sign-in details" to { signIn = profile }).takeIf { profile.asksSignIn },
                        ("Certificate" to { chooseCertificate(profile) }).takeIf { profile.usesKeyChain },
                        ("Delete" to { pendingDelete = profile }).takeUnless { profile.locked || state.active },
                    ),
                )
            }
        }
    }

    when (val item = pendingDelete) {
        is Profile -> ConfirmDelete(item.name, "The profile and its keys are removed from this device.", { viewModel.delete(item) }) { pendingDelete = null }
        is FailoverGroup -> ConfirmDelete(item.name, "Its profiles stay.", { viewModel.delete(item) }) { pendingDelete = null }
    }
    signIn?.let { profile ->
        SignInDialog(profile.name, onSave = { user, password -> viewModel.setSignIn(profile, user, password) }) { signIn = null }
    }
}

@Composable
private fun SignInDialog(name: String, onSave: (String, String) -> Unit, onDismiss: () -> Unit) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sign in to $name") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Saved on this device and used at each connection.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("Username") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(username, password); onDismiss() }, enabled = username.isNotBlank()) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** A KeyChain certificate, or none inline that one could replace. */
private val Profile.usesKeyChain: Boolean
    get() = (settings as? ProtocolSettings.OpenVpn)?.let { it.clientCert != null || "<cert>" !in it.ovpnConfig } == true

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun Status(state: HomeUiState, onConnect: () -> Unit, onDisconnect: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
        Text(state.headline(), style = MaterialTheme.typography.headlineSmall)
        state.detail()?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        Button(
            onClick = if (state.active) onDisconnect else onConnect,
            enabled = if (state.active) state.policy.allowUserDisconnect else state.selected != null,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (state.active) "Disconnect" else "Connect")
        }
        if (state.active && !state.policy.allowUserDisconnect) {
            Text("Your organization does not allow disconnecting.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun TargetRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    actions: List<Pair<String, () -> Unit>>,
) {
    var menu by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Column(modifier = Modifier.weight(1f)) {
            Text(title)
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
        Box {
            TextButton(onClick = { menu = true }) { Text("More") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                actions.forEach { (label, action) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = { menu = false; action() })
                }
            }
        }
    }
}

@Composable
private fun ConfirmDelete(name: String, text: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete $name?") },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = { onConfirm(); onDismiss() }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private fun HomeUiState.headline(): String = when (val t = tunnel) {
    TunnelState.Disconnected -> "Disconnected"
    is TunnelState.Connecting -> "Connecting to ${name(t.profileId)}…"
    is TunnelState.Connected -> "Connected to ${name(t.profileId)}"
    is TunnelState.FailingOver -> "Switching to ${name(t.toProfileId)}…"
    is TunnelState.Blocking -> "Traffic blocked by the kill switch"
    is TunnelState.Error -> "Not connected"
}

private fun HomeUiState.detail(): String? = when (val t = tunnel) {
    TunnelState.Disconnected -> null
    is TunnelState.Connecting -> listOfNotNull(
        t.groupId?.let { "Group ${groupName(it)}" },
        "attempt ${t.attempt}".takeIf { t.attempt > 1 },
        t.lastError,
    ).joinToString(" · ").ifEmpty { null }
    is TunnelState.Connected -> t.groupId?.let { "Group ${groupName(it)}" }
    is TunnelState.FailingOver -> "${name(t.fromProfileId)} stopped working: ${t.reason}"
    is TunnelState.Blocking -> "${t.reason}. Disconnect to use the network without the VPN."
    is TunnelState.Error -> t.reason
}

private fun FailoverGroup.subtitle(state: HomeUiState): String = listOfNotNull(
    profileIds.joinToString(" → ") { state.name(it) },
    if (source == ProfileSource.USER) null else "managed",
).joinToString(" · ")

private fun Profile.subtitle(policy: ManagedPolicy): String = listOfNotNull(
    protocol.label(),
    when (source) {
        ProfileSource.MANAGED_CONFIG -> "managed"
        ProfileSource.FILE_IMPORT -> "provisioned"
        ProfileSource.USER -> null
    },
    "split tunnel".takeIf { network.splitTunnel != SplitTunnel() },
    "not allowed by your organization".takeUnless { policy.allows(protocol) },
).joinToString(" · ")
