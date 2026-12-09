package com.pathfinder.vpn.feature.settings

import com.pathfinder.vpn.core.designsystem.appString
import androidx.compose.ui.res.stringResource
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.pathfinder.vpn.config.managed.ManagedPolicyRepository
import com.pathfinder.vpn.core.datastore.SettingsRepository
import com.pathfinder.vpn.core.designsystem.LocalAppLock
import com.pathfinder.vpn.core.designsystem.PathfinderSwitch
import com.pathfinder.vpn.core.designsystem.PathfinderTopBar
import com.pathfinder.vpn.core.model.AppIcon
import com.pathfinder.vpn.core.model.AppLockMode
import com.pathfinder.vpn.core.model.AppSettings
import com.pathfinder.vpn.core.model.DnsFilterMode
import com.pathfinder.vpn.core.model.KillSwitchMode
import com.pathfinder.vpn.core.model.ManagedPolicy
import com.pathfinder.vpn.core.model.NetworkRules
import com.pathfinder.vpn.core.model.SplitTunnel
import com.pathfinder.vpn.core.model.ThemeMode
import com.pathfinder.vpn.core.model.effectiveAppIcon
import com.pathfinder.vpn.core.model.effectiveAppLock
import com.pathfinder.vpn.core.model.effectiveAlwaysReconnect
import com.pathfinder.vpn.core.model.effectiveBlockOnStop
import com.pathfinder.vpn.core.model.effectiveHideLauncherIcon
import com.pathfinder.vpn.core.model.effectiveKillSwitch
import com.pathfinder.vpn.core.model.effectiveNetworkRules
import com.pathfinder.vpn.core.model.label
import com.pathfinder.vpn.tunnel.orchestrator.SystemVpn
import com.pathfinder.vpn.tunnel.orchestrator.SystemVpnStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repository: SettingsRepository,
    policyRepository: ManagedPolicyRepository,
    private val systemVpn: SystemVpnStatus,
) : ViewModel() {
    val policy: StateFlow<ManagedPolicy> = policyRepository.policy
    val problems: StateFlow<List<String>> = policyRepository.problems
    val system: StateFlow<SystemVpn?> = systemVpn.state

    /** Always-on and lockdown change in the system settings without telling the app. */
    fun refreshSystemVpn() = systemVpn.refresh()

    val settings: StateFlow<AppSettings> =
        repository.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    fun setTheme(mode: ThemeMode) {
        viewModelScope.launch { repository.setTheme(mode) }
    }

    fun setKillSwitch(enabled: Boolean) {
        if (policy.value.killSwitch == KillSwitchMode.ON_LOCKED) return
        viewModelScope.launch { repository.setKillSwitch(enabled) }
    }

    fun setAdjustPacketSize(enabled: Boolean) {
        viewModelScope.launch { repository.setAdjustPacketSize(enabled) }
    }

    fun setAlwaysReconnect(enabled: Boolean) {
        if (policy.value.alwaysReconnect != null) return
        viewModelScope.launch { repository.setAlwaysReconnect(enabled) }
    }

    fun setBlockOnStop(enabled: Boolean) {
        if (policy.value.blockOnStop != null) return
        viewModelScope.launch { repository.setBlockOnStop(enabled) }
    }

    /** Applied to the launcher by the app (AppIconSwitcher), which also follows the managed policy. */
    fun setAppIcon(icon: AppIcon) {
        if (policy.value.appIcon != null) return
        viewModelScope.launch { repository.setAppIcon(icon) }
    }

    fun setHideLauncherIcon(hide: Boolean) {
        if (policy.value.appIcon != null || policy.value.hideLauncherIcon != null) return
        viewModelScope.launch { repository.setHideLauncherIcon(hide) }
    }

    /** Stores the user's rules; managed keys win over them in effectiveNetworkRules. */
    fun setNetworkRules(rules: NetworkRules) {
        viewModelScope.launch { repository.setNetworkRules(rules) }
    }

    fun setAppLock(mode: AppLockMode) {
        if (policy.value.appLock != null) return
        viewModelScope.launch { repository.setAppLock(mode) }
    }

    fun setDiscreetText(text: String) {
        viewModelScope.launch { repository.setDiscreetNotificationText(text) }
    }
}

/** The pages under Settings; ad blocking, the firewall and the history are their own routes. */
private enum class SettingsPage(val title: String) {
    THEME(appString(R.string.settings_theme_2)),
    APP_ICON(appString(R.string.settings_app_icon_2)),
    APP_LOCK(appString(R.string.settings_app_lock)),
    KILL_SWITCH(appString(R.string.settings_kill_switch)),
    AUTOMATIC(appString(R.string.settings_automatic_connection)),
    PACKET_SIZE(appString(R.string.settings_packet_size)),
    CERTIFICATES(appString(R.string.settings_client_certificates)),
    MANAGED(appString(R.string.settings_managed_by_your_organization)),
}

/** A menu of short rows, each showing its current value; a row opens its page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenAdBlock: () -> Unit,
    onOpenFirewall: () -> Unit,
    onOpenHistory: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val policy by viewModel.policy.collectAsStateWithLifecycle()
    val problems by viewModel.problems.collectAsStateWithLifecycle()
    val system by viewModel.system.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        viewModel.refreshSystemVpn()
        onPauseOrDispose { }
    }
    var pageName by rememberSaveable { mutableStateOf<String?>(null) }
    val page = pageName?.let(SettingsPage::valueOf)
    BackHandler(enabled = page != null) { pageName = null }

    Scaffold(
        topBar = {
            PathfinderTopBar(
                title = { Text(page?.title ?: stringResource(R.string.settings_settings)) },
                navigationIcon = { TextButton(onClick = { if (page != null) pageName = null else onBack() }) { Text(stringResource(R.string.settings_back)) } },
            )
        },
    ) { padding ->
        // A new scroll position per page.
        key(page) {
            Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp)) {
                when (page) {
                    null -> SettingsMenu(settings, policy, problems, system, open = { pageName = it.name }, onOpenAdBlock, onOpenFirewall, onOpenHistory)
                    SettingsPage.THEME -> ThemeSection(policy.theme ?: settings.theme, locked = policy.theme != null, viewModel::setTheme)
                    SettingsPage.APP_ICON -> AppIconSection(settings, policy, viewModel::setAppIcon, viewModel::setDiscreetText, viewModel::setHideLauncherIcon)
                    SettingsPage.APP_LOCK -> AppLockSection(effectiveAppLock(settings, policy), locked = policy.appLock != null, viewModel::setAppLock)
                    SettingsPage.KILL_SWITCH -> KillSwitchSection(settings, policy, system, viewModel::setKillSwitch, viewModel::setBlockOnStop, viewModel::setAlwaysReconnect)
                    SettingsPage.AUTOMATIC -> NetworkRulesSection(effectiveNetworkRules(settings, policy), settings.networkRules, policy, viewModel::setNetworkRules)
                    SettingsPage.PACKET_SIZE -> PacketSizeSection(settings.adjustPacketSize, viewModel::setAdjustPacketSize)
                    SettingsPage.CERTIFICATES -> CertificatesPage()
                    SettingsPage.MANAGED -> ManagedSection(policy, problems)
                }
            }
        }
    }
}

@Composable
private fun SettingsMenu(
    settings: AppSettings,
    policy: ManagedPolicy,
    problems: List<String>,
    system: SystemVpn?,
    open: (SettingsPage) -> Unit,
    onOpenAdBlock: () -> Unit,
    onOpenFirewall: () -> Unit,
    onOpenHistory: () -> Unit,
) {
    val rules = effectiveNetworkRules(settings, policy)
    Group(stringResource(R.string.settings_appearance), first = true)
    NavigationRow(stringResource(R.string.settings_theme_2), (policy.theme ?: settings.theme).label) { open(SettingsPage.THEME) }
    NavigationRow(
        stringResource(R.string.settings_app_icon_2),
        when {
            effectiveHideLauncherIcon(settings, policy) -> stringResource(R.string.settings_hidden_from_the_home_screen)
            else -> effectiveAppIcon(settings, policy).let { if (it == AppIcon.DEFAULT) it.label else stringResource(R.string.settings_discreet, it.label) }
        },
    ) { open(SettingsPage.APP_ICON) }

    Group(stringResource(R.string.settings_security))
    NavigationRow(stringResource(R.string.settings_app_lock), effectiveAppLock(settings, policy).label) { open(SettingsPage.APP_LOCK) }

    Group(stringResource(R.string.settings_connection))
    NavigationRow(
        stringResource(R.string.settings_kill_switch),
        listOfNotNull(
            if (effectiveKillSwitch(settings, policy)) "On" else stringResource(R.string.settings_off),
            stringResource(R.string.settings_block_connections_without_vpn_is_on).takeIf { system?.lockdown == true },
            stringResource(R.string.settings_always_reconnect).takeIf { effectiveAlwaysReconnect(settings, policy) },
        ).joinToString(" · "),
    ) { open(SettingsPage.KILL_SWITCH) }
    NavigationRow(
        stringResource(R.string.settings_automatic_connection),
        listOfNotNull(
            stringResource(R.string.settings_untrusted_wi_fi).takeIf { rules.untrustedWifi },
            stringResource(R.string.settings_mobile_data).takeIf { rules.mobileData },
        ).takeIf { it.isNotEmpty() }?.joinToString(prefix = stringResource(R.string.settings_connects_on))
            ?: if (rules.disconnectOnTrusted) stringResource(R.string.settings_disconnects_on_trusted_wi_fi) else stringResource(R.string.settings_off),
    ) { open(SettingsPage.AUTOMATIC) }
    NavigationRow(
        stringResource(R.string.settings_packet_size),
        if (settings.adjustPacketSize) stringResource(R.string.settings_packet_size_on) else stringResource(R.string.settings_off),
    ) { open(SettingsPage.PACKET_SIZE) }

    Group(stringResource(R.string.settings_filtering))
    NavigationRow(stringResource(R.string.settings_ad_blocking), stringResource(R.string.settings_filtering_dns_or_local_blocklists), onOpenAdBlock)
    NavigationRow(stringResource(R.string.settings_firewall), stringResource(R.string.settings_block_or_allow_traffic_by_app), onOpenFirewall)

    Group(stringResource(R.string.settings_troubleshooting))
    NavigationRow(stringResource(R.string.settings_connection_history), stringResource(R.string.settings_when_the_vpn_connected_failed_over), onOpenHistory)
    NavigationRow(stringResource(R.string.settings_client_certificates), stringResource(R.string.settings_the_certificates_your_profiles_use_and)) {
        open(SettingsPage.CERTIFICATES)
    }

    if (policy.isManaged || problems.isNotEmpty()) {
        Group(stringResource(R.string.settings_your_organization))
        NavigationRow(
            stringResource(R.string.settings_managed_by_your_organization),
            stringResource(R.string.settings_settings_in_force, policy.describe().size) + (if (problems.isNotEmpty()) stringResource(R.string.settings_ignored_2, problems.size) else ""),
        ) { open(SettingsPage.MANAGED) }
    }
}

@Composable
private fun Group(title: String, first: Boolean = false) {
    if (!first) HorizontalDivider(Modifier.padding(vertical = 8.dp))
    Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 4.dp))
}

private val ThemeMode.label: String
    get() = when (this) {
        ThemeMode.SYSTEM -> appString(R.string.settings_follow_system)
        ThemeMode.LIGHT -> appString(R.string.settings_light)
        ThemeMode.DARK -> appString(R.string.settings_dark)
    }

private val AppLockMode.label: String
    get() = when (this) {
        AppLockMode.OFF -> appString(R.string.settings_off)
        AppLockMode.CHANGES -> appString(R.string.settings_to_change_settings_profiles_and_sign)
        AppLockMode.OPEN -> appString(R.string.settings_to_open_the_app)
    }

@Composable
private fun ThemeSection(theme: ThemeMode, locked: Boolean, onTheme: (ThemeMode) -> Unit) {
    if (locked) Text(stringResource(R.string.settings_set_by_your_organization), style = MaterialTheme.typography.bodySmall)
    ThemeMode.entries.forEach { mode ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(selected = theme == mode, enabled = !locked, role = Role.RadioButton, onClick = { onTheme(mode) })
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RadioButton(selected = theme == mode, onClick = null, enabled = !locked)
            Text(mode.label)
        }
    }
}

/** The app lock: the device's screen lock before opening the app or changing anything (app/AppLock.kt). */
@Composable
private fun AppLockSection(mode: AppLockMode, locked: Boolean, onMode: (AppLockMode) -> Unit) {
    val lock = LocalAppLock.current
    val available = lock.available
    Text(stringResource(R.string.settings_asks_for_your_fingerprint_face_or), style = MaterialTheme.typography.bodySmall)
    if (locked) Text(stringResource(R.string.settings_set_by_your_organization), style = MaterialTheme.typography.bodySmall)
    AppLockMode.entries.forEach { option ->
        val enabled = !locked && (option == AppLockMode.OFF || available)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(
                    selected = mode == option,
                    enabled = enabled,
                    role = Role.RadioButton,
                    // Turning it on proves the screen lock works; this screen is already unlocked otherwise.
                    onClick = {
                        if (mode == AppLockMode.OFF && option != AppLockMode.OFF) lock.confirm { onMode(option) } else onMode(option)
                    },
                )
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RadioButton(selected = mode == option, onClick = null, enabled = enabled)
            Text(option.label)
        }
    }
    Text(
        if (available) {
            stringResource(R.string.settings_locks_again_after_a_minute_away)
        } else {
            stringResource(R.string.settings_set_a_screen_lock_pin_pattern)
        },
        style = MaterialTheme.typography.bodySmall,
    )
}

/** Design section 10.2: a discreet launcher icon, and what the notification says meanwhile. */
@Composable
private fun AppIconSection(
    settings: AppSettings,
    policy: ManagedPolicy,
    onIcon: (AppIcon) -> Unit,
    onText: (String) -> Unit,
    onHide: (Boolean) -> Unit,
) {
    val icon = effectiveAppIcon(settings, policy)
    val locked = policy.appIcon != null
    val hideLocked = locked || policy.hideLauncherIcon != null
    val hidden = effectiveHideLauncherIcon(settings, policy)
    if (hideLocked) Text(stringResource(R.string.settings_set_by_your_organization), style = MaterialTheme.typography.bodySmall)
    SwitchRow(stringResource(R.string.settings_hide_from_the_home_screen_and), hidden, enabled = !hideLocked, onChange = onHide)
    if (hidden) {
        Text(
            stringResource(R.string.settings_pathfinder_keeps_running_in_the_background),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    if (!hidden) AppIcon.entries.forEach { option ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(selected = icon == option, enabled = !locked, role = Role.RadioButton, onClick = { onIcon(option) })
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RadioButton(selected = icon == option, onClick = null, enabled = !locked)
            Text(if (option == AppIcon.DEFAULT) option.label else stringResource(R.string.settings_discreet, option.label))
        }
    }
    Text(
        stringResource(R.string.settings_the_new_icon_appears_once_you),
        style = MaterialTheme.typography.bodySmall,
    )
    if (icon != AppIcon.DEFAULT) {
        var text by rememberSaveable(settings.discreetNotificationText) { mutableStateOf(settings.discreetNotificationText) }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.settings_notification_text)) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { onText(text) }, enabled = text != settings.discreetNotificationText) { Text(stringResource(R.string.settings_save)) }
        }
        Text(
            stringResource(R.string.settings_while_connected_android_always_shows_a),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** Design section 7.1: the app kill switch, and the system's always-on and lockdown, which only the system sets. */
@Composable
private fun KillSwitchSection(
    settings: AppSettings,
    policy: ManagedPolicy,
    system: SystemVpn?,
    onKillSwitch: (Boolean) -> Unit,
    onBlockOnStop: (Boolean) -> Unit,
    onAlwaysReconnect: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val killSwitch = effectiveKillSwitch(settings, policy)
    val locked = policy.killSwitch == KillSwitchMode.ON_LOCKED
    SwitchRow(stringResource(R.string.settings_block_traffic_while_reconnecting_or_failing), killSwitch, enabled = !locked, onChange = onKillSwitch)
    if (locked) Text(stringResource(R.string.settings_set_by_your_organization), style = MaterialTheme.typography.bodySmall)
    val blockLocked = policy.blockOnStop != null
    SwitchRow(
        stringResource(R.string.settings_stay_blocked_when_no_profile_works),
        effectiveBlockOnStop(settings, policy),
        enabled = killSwitch && !blockLocked,
        onChange = onBlockOnStop,
    )
    if (blockLocked) Text(stringResource(R.string.settings_set_by_your_organization), style = MaterialTheme.typography.bodySmall)
    val reconnectLocked = policy.alwaysReconnect != null
    SwitchRow(stringResource(R.string.settings_always_reconnect), effectiveAlwaysReconnect(settings, policy), enabled = !reconnectLocked, onChange = onAlwaysReconnect)
    Text(stringResource(R.string.settings_always_reconnect_desc), style = MaterialTheme.typography.bodySmall)
    if (reconnectLocked) Text(stringResource(R.string.settings_set_by_your_organization), style = MaterialTheme.typography.bodySmall)

    Text(stringResource(R.string.settings_system_vpn_settings), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
    Text(
        when (system) {
            null -> stringResource(R.string.settings_always_on_vpn_and_block_connections)
            else -> listOf(
                if (system.alwaysOn) stringResource(R.string.settings_always_on_vpn_on) else stringResource(R.string.settings_always_on_vpn_off),
                if (system.lockdown) stringResource(R.string.settings_block_connections_without_vpn_on) else stringResource(R.string.settings_block_connections_without_vpn_off),
            ).joinToString("\n")
        },
    )
    if (system?.lockdown != true) {
        Text(
            stringResource(R.string.settings_the_strongest_protection_android_blocks_all),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) {
        Text(stringResource(R.string.settings_open_android_vpn_settings))
    }
}

@Composable
internal fun SwitchRow(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, modifier = Modifier.weight(1f))
        PathfinderSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun NavigationRow(title: String, subtitle: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(vertical = 12.dp)) {
        Text(title)
        Text(subtitle, style = MaterialTheme.typography.bodySmall)
    }
}

/** The effective managed policy, so support can see what the MDM set (design section 10.1). */
@Composable
private fun ManagedSection(policy: ManagedPolicy, problems: List<String>) {
    Text(stringResource(R.string.settings_rules_your_organization_set_through_its), style = MaterialTheme.typography.bodySmall)
    policy.describe().forEach { Text(it, modifier = Modifier.padding(top = 4.dp)) }
    problems.forEach {
        Text(stringResource(R.string.settings_ignored, it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
}

private fun ManagedPolicy.describe(): List<String> = listOfNotNull(
    appString(R.string.settings_profiles_are_provided_by_the_mdm).takeIf { provisioningPayload != null },
    provisioningDirectory?.let { appString(R.string.settings_provisioning_folder, it) },
    provisioningSigningKey?.let { appString(R.string.settings_folder_files_must_be_signed_by) },
    provisioningDecryptionKey?.let { appString(R.string.settings_files_open_with_organization_key) },
    appString(R.string.settings_files_must_be_encrypted).takeIf { requireEncryptedFiles },
    deleteAfterImport?.let { if (it) appString(R.string.settings_imported_files_are_deleted) else appString(R.string.settings_imported_files_are_kept_in_processed) },
    defaultTargetRef?.let { appString(R.string.settings_default_connection, it) },
    appString(R.string.settings_connects_automatically_after_a_restart).takeIf { autoConnectOnBoot },
    appString(R.string.settings_adding_profiles_is_not_allowed).takeUnless { allowUserProfiles },
    appString(R.string.settings_switching_profiles_is_not_allowed).takeUnless { allowProfileSwitch },
    appString(R.string.settings_disconnecting_is_not_allowed).takeUnless { allowUserDisconnect },
    allowedProtocols?.let { protocols -> appString(R.string.settings_allowed_protocols) + protocols.sorted().joinToString { it.label() } },
    theme?.let { appString(R.string.settings_theme, it.name.lowercase()) },
    killSwitch?.let {
        when (it) {
            KillSwitchMode.OFF -> appString(R.string.settings_kill_switch_initially_off)
            KillSwitchMode.ON -> appString(R.string.settings_kill_switch_initially_on)
            KillSwitchMode.ON_LOCKED -> appString(R.string.settings_kill_switch_always_on)
        }
    },
    blockOnStop?.let { if (it) appString(R.string.settings_stays_blocked_when_no_profile_works) else appString(R.string.settings_never_stays_blocked_after_a_failure) },
    alwaysReconnect?.let { if (it) appString(R.string.settings_always_reconnects) else appString(R.string.settings_always_reconnect_off) },
    hideLauncherIcon?.let { if (it) appString(R.string.settings_hidden_from_the_home_screen_and) else appString(R.string.settings_always_shown_on_the_home_screen) },
    appLock?.let {
        when (it) {
            AppLockMode.OFF -> appString(R.string.settings_app_lock_off)
            AppLockMode.CHANGES -> appString(R.string.settings_app_lock_before_changes)
            AppLockMode.OPEN -> appString(R.string.settings_app_lock_before_opening_the_app)
        }
    },
    autoConnectUntrustedWifi?.let { if (it) appString(R.string.settings_connects_on_untrusted_wi_fi) else appString(R.string.settings_never_connects_by_itself_on_wi) },
    autoConnectMobileData?.let { if (it) appString(R.string.settings_connects_on_mobile_data) else appString(R.string.settings_never_connects_by_itself_on_mobile) },
    disconnectOnTrustedWifi?.let { if (it) appString(R.string.settings_disconnects_on_trusted_wi_fi) else appString(R.string.settings_stays_connected_on_trusted_wi_fi) },
    trustedWifiSsids?.let { appString(R.string.settings_trusted_wi_fi, it.joinToString()) },
    splitTunnelAppMode?.let {
        when (it) {
            SplitTunnel.AppMode.ALL -> appString(R.string.settings_every_app_uses_the_vpn)
            SplitTunnel.AppMode.INCLUDE_ONLY -> appString(R.string.settings_only_these_apps_use_the_vpn, splitTunnelPackages.joinToString())
            SplitTunnel.AppMode.EXCLUDE -> appString(R.string.settings_these_apps_bypass_the_vpn, splitTunnelPackages.joinToString())
        }
    },
    excludedRoutes.takeIf { it.isNotEmpty() }?.let { appString(R.string.settings_addresses_outside_the_vpn, it.joinToString()) },
    appString(R.string.settings_lan_access_allowed).takeIf { allowLan },
    healthCheckUrl?.let { appString(R.string.settings_health_check, it) },
    failoverConnectTimeoutSec?.let { appString(R.string.settings_s_per_connection_attempt, it) },
    appIcon?.let { appString(R.string.settings_app_icon, it.label) },
    dnsFilterMode?.let {
        when (it) {
            DnsFilterMode.OFF -> appString(R.string.settings_ad_blocking_off)
            DnsFilterMode.UPSTREAM -> appString(R.string.settings_ad_blocking_with_a_filtering_dns)
            DnsFilterMode.LOCAL -> appString(R.string.settings_ad_blocking_with_local_blocklists)
        }
    },
    dnsFilterUpstream.takeIf { it.isNotEmpty() }?.let { appString(R.string.settings_filtering_dns, it.joinToString()) },
    dnsBlocklistUrls.takeIf { it.isNotEmpty() }?.let { appString(R.string.settings_blocklists, it.joinToString()) },
    dnsBlockDoh?.let { if (it) appString(R.string.settings_dns_over_https_servers_blocked) else appString(R.string.settings_dns_over_https_servers_not_blocked) },
    firewallRules.takeIf { it.isNotEmpty() }?.let { appString(R.string.settings_firewall_rules, it.size) },
)

@Composable
private fun PacketSizeSection(enabled: Boolean, onChange: (Boolean) -> Unit) {
    SwitchRow(stringResource(R.string.settings_packet_size_switch), enabled, enabled = true, onChange = onChange)
    Text(stringResource(R.string.settings_packet_size_explained), style = MaterialTheme.typography.bodySmall)
    Text(stringResource(R.string.settings_packet_size_limits), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
}
