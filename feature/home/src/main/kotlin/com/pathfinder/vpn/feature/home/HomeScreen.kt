package com.pathfinder.vpn.feature.home

import com.pathfinder.vpn.core.designsystem.appString
import androidx.compose.ui.res.stringResource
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
import com.pathfinder.vpn.core.designsystem.LocalAppLock
import com.pathfinder.vpn.config.format.ProfileFormat
import com.pathfinder.vpn.config.format.ProfileFormats
import com.pathfinder.vpn.core.designsystem.SecureDialogProperties
import com.pathfinder.vpn.core.designsystem.LocalVpnStatusColors
import com.pathfinder.vpn.core.designsystem.PathfinderIcons
import com.pathfinder.vpn.core.designsystem.Wordmark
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
import androidx.compose.foundation.text.selection.SelectionContainer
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
import com.pathfinder.vpn.core.designsystem.PathfinderTopBar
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
import com.pathfinder.vpn.core.certs.chooseAlias
import com.pathfinder.vpn.core.model.ConnectTarget
import com.pathfinder.vpn.core.model.FailoverGroup
import com.pathfinder.vpn.core.model.ManagedPolicy
import com.pathfinder.vpn.core.model.Profile
import com.pathfinder.vpn.core.model.ProfileSource
import com.pathfinder.vpn.core.model.Protocol
import com.pathfinder.vpn.core.model.ProtocolSettings
import com.pathfinder.vpn.core.model.joinKeyRef
import com.pathfinder.vpn.core.model.SplitTunnel
import com.pathfinder.vpn.core.model.TunnelState
import com.pathfinder.vpn.core.model.label
import com.pathfinder.vpn.core.model.supportsTransport
import com.pathfinder.vpn.tunnel.api.Relay
import com.pathfinder.vpn.tunnel.api.displayAddress
import com.pathfinder.vpn.tunnel.orchestrator.HealthStatus
import com.pathfinder.vpn.tunnel.orchestrator.Throughput
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpenSettings: () -> Unit,
    enterprisePilot: Boolean = false,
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
    val relayNow by viewModel.relay.collectAsStateWithLifecycle()
    val addresses by viewModel.addresses.collectAsStateWithLifecycle()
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
    var relay by remember { mutableStateOf<Profile?>(null) }
    var browserSignIn by remember { mutableStateOf<Profile?>(null) }
    var deviceId by remember { mutableStateOf<Profile?>(null) }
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
                        TextButton(onClick = { lock.guard(onOpenImport) }, colors = quietButton()) { Text(stringResource(R.string.home_import)) }
                        TextButton(onClick = { lock.guard(onOpenSettings) }, colors = quietButton()) { Text(stringResource(R.string.home_settings)) }
                    },
                )
            } else {
                // Enable when every checked profile is disabled, else disable.
                val enable = picked.isNotEmpty() && picked.none { it.enabled }
                PathfinderTopBar(
                    title = { Text(stringResource(R.string.home_selected, picked.size)) },
                    navigationIcon = { TextButton(onClick = { selection = null }, colors = quietButton()) { Text(stringResource(R.string.home_cancel)) } },
                    actions = {
                        TextButton(onClick = { lock.guard { viewModel.setEnabled(picked.map { it.id }, enable); selection = null } }, enabled = picked.isNotEmpty()) {
                            Text(if (enable) stringResource(R.string.home_enable) else stringResource(R.string.home_disable))
                        }
                        TextButton(onClick = { lock.guard { confirmBulkDelete = true } }, enabled = picked.isNotEmpty()) { Text(stringResource(R.string.home_delete)) }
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
                    text = { Text(stringResource(R.string.home_add_profile)) },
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
            if (enterprisePilot) item {
                Text(
                    stringResource(R.string.home_enterprise_pilot),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            item {
                Status(
                    state,
                    throughput = throughput.takeIf { state.tunnel is TunnelState.Connected },
                    health = health,
                    relay = relayNow,
                    addresses = addresses,
                    onConnect = { VpnService.prepare(context)?.let(consent::launch) ?: viewModel.connect() },
                    onDisconnect = viewModel::disconnect,
                )
            }

            if (state.groups.isNotEmpty() || state.policy.allowUserProfiles) {
                item {
                    Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.home_failover_groups), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        if (state.policy.allowUserProfiles && state.profiles.size > 1) {
                            TextButton(onClick = { lock.guard { onEditGroup(null) } }, colors = quietButton()) { Text(stringResource(R.string.home_new_group)) }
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
                            (if (group.locked) stringResource(R.string.home_view) else stringResource(R.string.home_edit)) to { onEditGroup(group.id) },
                            (stringResource(R.string.home_delete) to { pendingDelete = group }).takeUnless { group.locked || state.active },
                        ),
                    )
                }
                if (state.groups.isEmpty()) {
                    item { Text(stringResource(R.string.home_try_several_profiles_in_order_needs), style = MaterialTheme.typography.bodySmall) }
                }
            }

            item {
                Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.home_profiles_2), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    if (selection != null) {
                        val all = picked.size == selectable.size
                        TextButton(onClick = { selection = if (all) emptyList() else selectable.map { it.id } }, colors = quietButton()) {
                            Text(if (all) stringResource(R.string.home_select_none) else stringResource(R.string.home_select_all))
                        }
                    } else if (selectable.isNotEmpty()) {
                        TextButton(onClick = { selection = emptyList() }, colors = quietButton()) { Text(stringResource(R.string.home_select)) }
                    }
                }
            }
            if (state.profiles.isEmpty()) {
                item {
                    Text(
                        if (state.policy.allowUserProfiles) stringResource(R.string.home_no_profiles_yet_tap_add_profile)
                        else stringResource(R.string.home_no_profiles_yet_your_organization_provides),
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
                        (stringResource(R.string.home_edit) to { onEditProfile(profile.id) }).takeIf { state.canEdit(profile) },
                        (stringResource(R.string.home_clone) to { viewModel.clone(profile) }).takeIf { state.canClone(profile) },
                        stringResource(R.string.home_split_tunneling) to { onOpenSplitTunnel(profile.id) },
                        // Always listed, so a managed or connected profile shows why it can't change.
                        (stringResource(R.string.home_relay_menu) to { relay = profile }).takeIf { profile.protocol.supportsTransport() },
                        (stringResource(R.string.home_sign_in_details) to { signIn = profile }).takeIf { profile.asksSignIn },
                        (stringResource(R.string.home_sign_in_with_browser_2) to { browserSignIn = profile }).takeIf { state.canBrowserSignIn(profile) },
                        (stringResource(R.string.home_device_id) to { deviceId = profile }).takeIf { viewModel.hasDeviceId(profile) },
                        (stringResource(R.string.home_export_2) to { exporting = profile }).takeIf { ProfileFormats.available(profile).isNotEmpty() },
                        (stringResource(R.string.home_certificate) to { chooseCertificate(profile) }).takeIf { profile.usesKeyChain },
                        ((if (profile.enabled) stringResource(R.string.home_disable) else stringResource(R.string.home_enable)) to { viewModel.setEnabled(listOf(profile.id), !profile.enabled) })
                            .takeIf { state.canSelect(profile) },
                        (stringResource(R.string.home_delete) to { pendingDelete = profile }).takeUnless { profile.locked || state.active },
                    ),
                )
            }
        }
    }

    if (confirmBulkDelete) {
        val ids = picked.map { it.id }
        ConfirmDelete(
            name = if (ids.size == 1) picked.first().name else stringResource(R.string.home_profiles, ids.size),
            text = stringResource(R.string.home_the_profiles_and_their_keys_are),
            onConfirm = { viewModel.delete(ids); selection = null },
        ) { confirmBulkDelete = false }
    }
    when (val item = pendingDelete) {
        is Profile -> ConfirmDelete(item.name, stringResource(R.string.home_the_profile_and_its_keys_are), { viewModel.delete(item) }) { pendingDelete = null }
        is FailoverGroup -> ConfirmDelete(item.name, stringResource(R.string.home_its_profiles_stay), { viewModel.delete(item) }) { pendingDelete = null }
    }
    deviceId?.let { profile -> DeviceIdDialog(profile, viewModel::deviceId) { deviceId = null } }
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
    relay?.let { profile ->
        RelayDialog(
            profile,
            readOnlyReason = when {
                state.canEdit(profile) -> null
                profile.locked -> stringResource(R.string.home_relay_locked)
                state.active -> stringResource(R.string.home_relay_disconnect_first)
                else -> stringResource(R.string.home_relay_not_allowed)
            },
            loadCredentials = { viewModel.relayCredentials(profile) },
            onTest = { transport, credentials -> viewModel.testRelay(profile, transport, credentials) },
            chooseCertificate = { preselect, server -> context.findActivity()?.let { chooseAlias(it, preselect, server) } },
            onSave = { transport, credentials -> viewModel.setTransport(profile, transport, credentials) },
        ) { relay = null }
    }
    qrCode?.let { (name, text) -> QrCodeDialog(name, text) { qrCode = null } }
    exportMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { viewModel.exportMessage.value = null },
            title = { Text(stringResource(R.string.home_export_2)) },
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
        title = { Text(stringResource(R.string.home_sign_in_to, name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.home_saved_on_this_device_and_used), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(stringResource(R.string.home_username)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.home_password)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(username, password); onDismiss() }, enabled = username.isNotBlank()) { Text(stringResource(R.string.home_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.home_cancel)) } },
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
    relay: Relay?,
    addresses: List<String>,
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
                hero == HeroState.CONNECTED -> stringResource(R.string.home_protected)
                hero == HeroState.CONNECTING -> stringResource(R.string.home_tap_to_cancel)
                state.active -> stringResource(R.string.home_tap_to_disconnect)
                else -> stringResource(R.string.home_tap_to_connect)
            },
            actionLabel = if (state.active) stringResource(R.string.home_disconnect) else stringResource(R.string.home_connect),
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
        if (state.tunnel is TunnelState.Connected && addresses.isNotEmpty()) {
            // Selectable, so a long press copies it.
            SelectionContainer {
                Text(
                    stringResource(R.string.home_vpn_address, addresses.joinToString(", ", transform = ::displayAddress)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
        if (state.active && !state.policy.allowUserDisconnect) {
            Text(stringResource(R.string.home_your_organization_does_not_allow_disconnecting), style = MaterialTheme.typography.bodySmall)
        }
        throughput?.let { ThroughputChart(it, Modifier.fillMaxWidth().padding(top = 8.dp)) }
        if (state.tunnel is TunnelState.Connected) health?.let { HealthBox(it, state.whenLost(), Modifier.fillMaxWidth()) }
        if (state.tunnel is TunnelState.Connected) relay?.let { RelayBox(it, Modifier.fillMaxWidth()) }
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
            Button(onClick = onSwitch, contentPadding = PaddingValues(horizontal = 16.dp)) { Text(stringResource(R.string.home_connect)) }
        }
        if (checked == null) Box {
            IconButton(onClick = { menu = true }) { Icon(PathfinderIcons.MoreVert, contentDescription = stringResource(R.string.home_more_options_for, title)) }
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
    val usesKey = profile.settings.joinKeyRef != null
    val tailscale = profile.protocol == Protocol.TAILSCALE
    val name = profile.protocol.label()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.home_sign_in_with_browser)) },
        text = {
            Text(
                stringResource(R.string.home_this_phone_leaves_and_joins_again, name, name) +
                    (if (!usesKey) "" else if (tailscale) stringResource(R.string.home_auth_key_removed) else stringResource(R.string.home_setup_key_removed)) +
                    (if (tailscale) stringResource(R.string.home_the_admin_console_then_lists_the) else stringResource(R.string.home_the_dashboard_then_lists_the_phone)),
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(); onDismiss() }) { Text(stringResource(R.string.home_sign_in)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.home_cancel)) } },
    )
}

@Composable
private fun ConfirmDelete(name: String, text: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.home_delete_2, name)) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = { onConfirm(); onDismiss() }) { Text(stringResource(R.string.home_delete)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.home_cancel)) } },
    )
}

private fun HomeUiState.headline(): String = when (val t = tunnel) {
    TunnelState.Disconnected -> appString(R.string.home_disconnected)
    is TunnelState.Connecting -> appString(if (t.reconnecting) R.string.home_reconnecting_to else R.string.home_connecting_to, name(t.profileId))
    is TunnelState.Connected -> appString(R.string.home_connected_to, name(t.profileId))
    is TunnelState.FailingOver -> appString(R.string.home_switching_to, name(t.toProfileId))
    is TunnelState.Blocking -> appString(R.string.home_traffic_blocked_by_the_kill_switch)
    is TunnelState.Error -> appString(R.string.home_not_connected)
}

private fun HomeUiState.detail(): String? = when (val t = tunnel) {
    TunnelState.Disconnected -> null
    is TunnelState.Connecting -> listOfNotNull(
        t.groupId?.let { appString(R.string.home_group, groupName(it)) },
        appString(R.string.home_attempt, t.attempt).takeIf { t.attempt > 1 },
        t.lastError,
    ).joinToString(" · ").ifEmpty { null }
    is TunnelState.Connected -> t.groupId?.let { appString(R.string.home_group, groupName(it)) }
    is TunnelState.FailingOver -> appString(R.string.home_stopped_working, name(t.fromProfileId), t.reason)
    is TunnelState.Blocking -> appString(R.string.home_disconnect_to_use_the_network_without, t.reason)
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
    appString(R.string.home_split_tunnel).takeIf { network.splitTunnel != SplitTunnel() },
    appString(R.string.home_relay_subtitle).takeIf { network.transport != null },
    appString(R.string.home_not_allowed_by_your_organization).takeUnless { policy.allows(protocol) },
).joinToString(" · ")
