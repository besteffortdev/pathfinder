package com.example.pathfinder_vpn.feature.home

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import com.example.pathfinder_vpn.core.designsystem.LocalAppLock
import com.example.pathfinder_vpn.config.format.ProfileFormat
import com.example.pathfinder_vpn.config.format.ProfileFormats
import com.example.pathfinder_vpn.core.designsystem.SecureDialogProperties
import com.example.pathfinder_vpn.core.designsystem.LocalVpnStatusColors
import com.example.pathfinder_vpn.core.designsystem.PathfinderIcons
import com.example.pathfinder_vpn.core.designsystem.Wordmark
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.example.pathfinder_vpn.core.designsystem.PathfinderTopBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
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
import com.example.pathfinder_vpn.tunnel.orchestrator.HealthStatus
import com.example.pathfinder_vpn.tunnel.orchestrator.Throughput
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpenSettings: () -> Unit,
    onAddProfile: () -> Unit,
    onOpenImport: () -> Unit,
    onOpenSplitTunnel: (profileId: String) -> Unit,
    onEditGroup: (groupId: String?) -> Unit,
    onEditProfile: (profileId: String) -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val throughput by viewModel.throughput.collectAsStateWithLifecycle()
    val health by viewModel.health.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var pendingDelete by remember { mutableStateOf<Any?>(null) }
    // Bulk selection: null outside selection mode, else the checked profile ids.
    var selection by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var confirmBulkDelete by remember { mutableStateOf(false) }
    val selectable = state.profiles.filter(state::canSelect)
    val picked = selection?.let { ids -> selectable.filter { it.id in ids } }.orEmpty()
    LaunchedEffect(state.active) { if (state.active) selection = null }
    // While connected, a tap picks a row to switch to (its own Connect button) instead of
    // changing the default at once. Saved as a ConnectTarget key.
    var switchTo by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingTarget = switchTo?.let(ConnectTarget::parse)?.takeIf { state.active && it != state.selected }
    val pick: (ConnectTarget) -> Unit = { target ->
        if (!state.active) {
            viewModel.select(target)
        } else {
            // A second tap on the picked row, or a tap on the connected one, cancels the pick.
            switchTo = target.key.takeUnless { target == state.selected || target == pendingTarget }
        }
    }
    val switch: (ConnectTarget) -> Unit = { target ->
        switchTo = null
        viewModel.switchTo(target)
    }
    BackHandler(enabled = selection != null) { selection = null }
    var signIn by remember { mutableStateOf<Profile?>(null) }
    var exporting by remember { mutableStateOf<Profile?>(null) }
    var browserSignIn by remember { mutableStateOf<Profile?>(null) }
    var qrCode by remember { mutableStateOf<Pair<String, String>?>(null) }
    val exportMessage by viewModel.exportMessage.collectAsStateWithLifecycle()
    val savePicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        viewModel.saveExport(context.contentResolver, it)
    }
    // App lock "changes": everything but connecting and switching asks first.
    val lock = LocalAppLock.current
    val scope = rememberCoroutineScope()
    // The system picker also grants the app the alias, which a provisioned profile needs once.
    val chooseCertificate = { profile: Profile ->
        val activity = context.findActivity()
        val current = profile.keyChainAlias
        if (activity != null) scope.launch { chooseAlias(activity, current)?.let { viewModel.setCertificate(profile, it) } }
    }

    // One-time VPN consent (skipped when the MDM sets the app as always-on VPN).
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) viewModel.connect()
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
    LaunchedEffect(Unit) {
        val wanted = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
            // Android 17: without it, servers on the local network (a home router) are unreachable.
            if (Build.VERSION.SDK_INT >= ANDROID_17) add(ACCESS_LOCAL_NETWORK)
        }.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) permissions.launch(wanted.toTypedArray())
    }

    Scaffold(
        topBar = {
            if (selection == null) {
                PathfinderTopBar(
                    title = { Wordmark() },
                    actions = {
                        TextButton(onClick = { lock.guard(onOpenImport) }, colors = quietButton()) { Text("Import") }
                        TextButton(onClick = { lock.guard(onOpenSettings) }, colors = quietButton()) { Text("Settings") }
                    },
                )
            } else {
                // Enable when every checked profile is disabled, else disable.
                val enable = picked.isNotEmpty() && picked.none { it.enabled }
                PathfinderTopBar(
                    title = { Text("${picked.size} selected") },
                    navigationIcon = { TextButton(onClick = { selection = null }, colors = quietButton()) { Text("Cancel") } },
                    actions = {
                        TextButton(onClick = { lock.guard { viewModel.setEnabled(picked.map { it.id }, enable); selection = null } }, enabled = picked.isNotEmpty()) {
                            Text(if (enable) "Enable" else "Disable")
                        }
                        TextButton(onClick = { lock.guard { confirmBulkDelete = true } }, enabled = picked.isNotEmpty()) { Text("Delete") }
                    },
                )
            }
        },
        floatingActionButton = {
            if (state.policy.allowUserProfiles && selection == null) {
                // Navy, not amber: the Connect button is the screen's one amber element.
                ExtendedFloatingActionButton(
                    onClick = { lock.guard(onAddProfile) },
                    icon = { Icon(PathfinderIcons.Add, contentDescription = null) },
                    text = { Text("Add profile") },
                    shape = CircleShape,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
            // Room below the last row, so the floating button never covers its "More".
            contentPadding = PaddingValues(bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Status(
                    state,
                    throughput = throughput.takeIf { state.tunnel is TunnelState.Connected },
                    health = health,
                    onConnect = { VpnService.prepare(context)?.let(consent::launch) ?: viewModel.connect() },
                    onDisconnect = viewModel::disconnect,
                )
            }

            if (state.groups.isNotEmpty() || state.policy.allowUserProfiles) {
                item {
                    Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Failover groups", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        if (state.policy.allowUserProfiles && state.profiles.size > 1) {
                            TextButton(onClick = { lock.guard { onEditGroup(null) } }, colors = quietButton()) { Text("New group") }
                        }
                    }
                }
                items(state.groups, key = { "group:${it.id}" }) { group ->
                    val target = ConnectTarget.Group(group.id)
                    TargetRow(
                        title = group.name,
                        subtitle = group.subtitle(state),
                        selected = state.selected == target,
                        enabled = state.policy.allowProfileSwitch,
                        onSelect = { pick(target) },
                        onSwitch = { switch(target) }.takeIf { pendingTarget == target },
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

            item {
                Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Profiles", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    if (selection != null) {
                        val all = picked.size == selectable.size
                        TextButton(onClick = { selection = if (all) emptyList() else selectable.map { it.id } }, colors = quietButton()) {
                            Text(if (all) "Select none" else "Select all")
                        }
                    } else if (selectable.isNotEmpty()) {
                        TextButton(onClick = { selection = emptyList() }, colors = quietButton()) { Text("Select") }
                    }
                }
            }
            if (state.profiles.isEmpty()) {
                item {
                    Text(
                        if (state.policy.allowUserProfiles) "No profiles yet. Tap \"Add profile\" to create one."
                        else "No profiles yet. Your organization provides them.",
                    )
                }
            }
            items(state.profiles, key = { "profile:${it.id}" }) { profile ->
                val ids = selection
                val target = ConnectTarget.Single(profile.id)
                TargetRow(
                    title = profile.name,
                    subtitle = profile.subtitle(state.policy),
                    selected = state.selected == target,
                    enabled = state.policy.allowProfileSwitch && state.policy.allows(profile.protocol) && profile.enabled,
                    onSelect = { pick(target) },
                    onSwitch = { switch(target) }.takeIf { pendingTarget == target },
                    icon = { ProtocolIcon(profile.protocol) },
                    dimmed = !profile.enabled,
                    checked = ids?.let { profile.id in it && state.canSelect(profile) },
                    checkable = state.canSelect(profile),
                    onCheck = { selection = ids?.let { if (profile.id in it) it - profile.id else it + profile.id } },
                    actions = listOfNotNull(
                        ("Edit" to { onEditProfile(profile.id) }).takeIf { state.canEdit(profile) },
                        ("Clone" to { viewModel.clone(profile) }).takeIf { state.canClone(profile) },
                        "Split tunneling" to { onOpenSplitTunnel(profile.id) },
                        ("Sign-in details" to { signIn = profile }).takeIf { profile.asksSignIn },
                        ("Sign in with browser" to { browserSignIn = profile }).takeIf { state.canBrowserSignIn(profile) },
                        ("Export" to { exporting = profile }).takeIf { ProfileFormats.available(profile).isNotEmpty() },
                        ("Certificate" to { chooseCertificate(profile) }).takeIf { profile.usesKeyChain },
                        ((if (profile.enabled) "Disable" else "Enable") to { viewModel.setEnabled(listOf(profile.id), !profile.enabled) })
                            .takeIf { state.canSelect(profile) },
                        ("Delete" to { pendingDelete = profile }).takeUnless { profile.locked || state.active },
                    ),
                )
            }
        }
    }

    if (confirmBulkDelete) {
        val ids = picked.map { it.id }
        ConfirmDelete(
            name = if (ids.size == 1) picked.first().name else "${ids.size} profiles",
            text = "The profiles and their keys are removed from this device.",
            onConfirm = { viewModel.delete(ids); selection = null },
        ) { confirmBulkDelete = false }
    }
    when (val item = pendingDelete) {
        is Profile -> ConfirmDelete(item.name, "The profile and its keys are removed from this device.", { viewModel.delete(item) }) { pendingDelete = null }
        is FailoverGroup -> ConfirmDelete(item.name, "Its profiles stay.", { viewModel.delete(item) }) { pendingDelete = null }
    }
    browserSignIn?.let { profile ->
        BrowserSignInDialog(profile, onConfirm = { viewModel.browserSignIn(profile) }) { browserSignIn = null }
    }
    signIn?.let { profile ->
        SignInDialog(profile.name, onSave = { user, password -> viewModel.setSignIn(profile, user, password) }) { signIn = null }
    }
    exporting?.let { profile ->
        ExportProfileDialog(
            profile,
            onExport = { format, credentials, password ->
                scope.launch {
                    val export = viewModel.prepareExport(profile, format, credentials, password) ?: return@launch
                    if (format == ProfileFormat.WIREGUARD_QR) qrCode = profile.name to export.text else savePicker.launch(export.fileName)
                }
            },
        ) { exporting = null }
    }
    qrCode?.let { (name, text) -> QrCodeDialog(name, text) { qrCode = null } }
    exportMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { viewModel.exportMessage.value = null },
            title = { Text("Export") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { viewModel.exportMessage.value = null }) { Text("OK") } },
        )
    }
}

/** Steel, not amber: amber is kept for the Connect button and the chosen row (style guide section 1). */
@Composable
private fun quietButton() = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.secondary)

@Composable
private fun SignInDialog(name: String, onSave: (String, String) -> Unit, onDismiss: () -> Unit) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = SecureDialogProperties, // no screenshots of the password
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
private const val ANDROID_17 = 37
private const val ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

private val Profile.usesKeyChain: Boolean
    get() = keyChainAlias != null ||
        (settings as? ProtocolSettings.OpenVpn)?.let { "<cert>" !in it.ovpnConfig } == true

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun Status(
    state: HomeUiState,
    throughput: Throughput?,
    health: HealthStatus?,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val hero = when (state.tunnel) {
        is TunnelState.Connected -> HeroState.CONNECTED
        is TunnelState.Connecting, is TunnelState.FailingOver -> HeroState.CONNECTING
        else -> HeroState.OFF
    }
    val status = LocalVpnStatusColors.current
    val statusColor = when (state.tunnel) {
        is TunnelState.Connected -> status.connected
        is TunnelState.Connecting, is TunnelState.FailingOver -> status.connecting
        is TunnelState.Blocking, is TunnelState.Error -> status.error
        TunnelState.Disconnected -> status.disconnected
    }
    // Connecting pulses (style guide section 2); other states hold still.
    val pulse = if (hero == HeroState.CONNECTING) {
        val alpha by rememberInfiniteTransition(label = "pulse").animateFloat(
            initialValue = 1f,
            targetValue = 0.45f,
            animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "alpha",
        )
        alpha
    } else {
        1f
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
    ) {
        ConnectButton(
            state = hero,
            label = when {
                hero == HeroState.CONNECTED -> "Protected"
                hero == HeroState.CONNECTING -> "Tap to cancel"
                state.active -> "Tap to disconnect"
                else -> "Tap to connect"
            },
            actionLabel = if (state.active) "Disconnect" else "Connect",
            enabled = if (state.active) state.policy.allowUserDisconnect else state.selected != null,
            onClick = if (state.active) onDisconnect else onConnect,
        )
        Text(
            state.headline(),
            style = MaterialTheme.typography.titleMedium,
            color = statusColor,
            textAlign = TextAlign.Center,
            modifier = Modifier.alpha(pulse),
        )
        state.detail()?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        if (state.active && !state.policy.allowUserDisconnect) {
            Text("Your organization does not allow disconnecting.", style = MaterialTheme.typography.bodySmall)
        }
        throughput?.let { ThroughputChart(it, Modifier.fillMaxWidth().padding(top = 8.dp)) }
        if (state.tunnel is TunnelState.Connected) health?.let { HealthBox(it, state.whenLost(), Modifier.fillMaxWidth()) }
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
    /** Non-null on the row picked while connected: it is highlighted and offers Connect. */
    onSwitch: (() -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    dimmed: Boolean = false,
    checked: Boolean? = null,   // non-null in bulk selection mode
    checkable: Boolean = false,
    onCheck: () -> Unit = {},
) {
    var menu by remember { mutableStateOf(false) }
    val click = if (checked != null) {
        Modifier.toggleable(value = checked, enabled = checkable, role = Role.Checkbox, onValueChange = { onCheck() })
    } else {
        Modifier.selectable(selected = selected || onSwitch != null, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
    }
    // A card per row; the default target gets the amber outline (style guide section 6), the row
    // picked to switch to a steel one.
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    val outline = when {
        checked != null -> Modifier
        selected -> Modifier.border(2.dp, colors.primary, shape)
        onSwitch != null -> Modifier.border(2.dp, colors.secondary, shape)
        else -> Modifier
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(shape)
            .background(colors.surfaceVariant)
            .then(outline)
            .then(click)
            .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = if (checked == null) 0.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (checked != null) Checkbox(checked = checked, onCheckedChange = null, enabled = checkable)
        icon?.let { Box(Modifier.alpha(if (dimmed) 0.4f else 1f)) { it() } }
        Column(modifier = Modifier.weight(1f).alpha(if (dimmed) 0.6f else 1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = if (onSwitch != null) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        if (onSwitch != null && checked == null) {
            Button(onClick = onSwitch, contentPadding = PaddingValues(horizontal = 16.dp)) { Text("Connect") }
        }
        if (checked == null) Box {
            IconButton(onClick = { menu = true }) { Icon(PathfinderIcons.MoreVert, contentDescription = "More options for $title") }
            val lock = LocalAppLock.current
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                actions.forEach { (label, action) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = { menu = false; lock.guard(action) })
                }
            }
        }
    }
}

@Composable
private fun BrowserSignInDialog(profile: Profile, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val usesKey = (profile.settings as? ProtocolSettings.Netbird)?.setupKeyRef != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sign in with browser?") },
        text = {
            Text(
                "This phone leaves NetBird and joins again with your NetBird account: " +
                    "the sign-in page opens in your browser while it connects. " +
                    (if (usesKey) "The setup key is removed from this profile. " else "") +
                    "The dashboard then lists the phone as a new peer; remove the old one there.",
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(); onDismiss() }) { Text("Sign in") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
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
    // Same words as the profiles' subtitles.
    when (source) {
        ProfileSource.MANAGED_CONFIG -> "managed"
        ProfileSource.FILE_IMPORT -> "provisioned"
        ProfileSource.USER -> null
    },
).joinToString(" · ")

private fun Profile.subtitle(policy: ManagedPolicy): String = listOfNotNull(
    protocol.label(),
    when (source) {
        ProfileSource.MANAGED_CONFIG -> "managed"
        ProfileSource.FILE_IMPORT -> "provisioned"
        ProfileSource.USER -> null
    },
    "disabled".takeUnless { enabled },
    "split tunnel".takeIf { network.splitTunnel != SplitTunnel() },
    "not allowed by your organization".takeUnless { policy.allows(protocol) },
).joinToString(" · ")
