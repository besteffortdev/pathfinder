package com.example.pathfinder_vpn.feature.settings

import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import android.content.Intent
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import android.provider.Settings
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.ui.platform.LocalContext
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.config.managed.ManagedPolicyRepository
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.clickable
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.model.DnsFilterMode
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.model.KillSwitchMode
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.model.SplitTunnel
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.model.effectiveKillSwitch
import com.example.pathfinder_vpn.core.model.effectiveBlockOnStop
import com.example.pathfinder_vpn.core.model.effectiveHideLauncherIcon
import com.example.pathfinder_vpn.core.model.effectiveAppLock
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.tunnel.orchestrator.SystemVpn
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.tunnel.orchestrator.SystemVpnStatus
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.model.ManagedPolicy
import com.example.pathfinder_vpn.core.model.NetworkRules
import com.example.pathfinder_vpn.core.model.effectiveNetworkRules
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.rememberScrollState
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.verticalScroll
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.HorizontalDivider
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import kotlinx.coroutines.flow.StateFlow
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.Arrangement
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.Column
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.Row
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.fillMaxSize
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.fillMaxWidth
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.padding
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.selection.selectable
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.selection.toggleable
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.ExperimentalMaterial3Api
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.MaterialTheme
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.RadioButton
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.Scaffold
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.Text
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.TextButton
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.designsystem.PathfinderTopBar
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.runtime.Composable
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.runtime.getValue
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.ui.Alignment
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.ui.Modifier
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.ui.semantics.Role
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.ui.unit.dp
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.lifecycle.ViewModel
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.lifecycle.viewModelScope
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.datastore.SettingsRepository
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.OutlinedTextField
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.runtime.mutableStateOf
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.runtime.saveable.rememberSaveable
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.runtime.setValue
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.model.AppIcon
import com.example.pathfinder_vpn.core.model.AppLockMode
import com.example.pathfinder_vpn.core.designsystem.LocalAppLock
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.model.AppSettings
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.model.ThemeMode
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.model.effectiveAppIcon
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.model.label
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import dagger.hilt.android.lifecycle.HiltViewModel
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import javax.inject.Inject
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import kotlinx.coroutines.flow.SharingStarted
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import kotlinx.coroutines.flow.stateIn
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import kotlinx.coroutines.launch

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repository: SettingsRepository,
    policyRepository: ManagedPolicyRepository,
    systemVpn: SystemVpnStatus,
) : ViewModel() {
    val policy: StateFlow<ManagedPolicy> = policyRepository.policy
    val problems: StateFlow<List<String>> = policyRepository.problems
    val system: StateFlow<SystemVpn?> = systemVpn.state

    val settings: StateFlow<AppSettings> =
        repository.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    fun setTheme(mode: ThemeMode) {
        viewModelScope.launch { repository.setTheme(mode) }
    }

    fun setKillSwitch(enabled: Boolean) {
        if (policy.value.killSwitch == KillSwitchMode.ON_LOCKED) return
        viewModelScope.launch { repository.setKillSwitch(enabled) }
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
    val theme = policy.theme ?: settings.theme

    Scaffold(
        topBar = {
            PathfinderTopBar(
                title = { Text("Settings") },
                navigationIcon = { TextButton(onClick = onBack) { Text("Back") } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp)) {
            Text("Theme", style = MaterialTheme.typography.titleMedium)
            if (policy.theme != null) Text("Set by your organization.", style = MaterialTheme.typography.bodySmall)
            ThemeMode.entries.forEach { mode ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = theme == mode,
                            enabled = policy.theme == null,
                            role = Role.RadioButton,
                            onClick = { viewModel.setTheme(mode) },
                        )
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RadioButton(selected = theme == mode, onClick = null, enabled = policy.theme == null)
                    Text(
                        when (mode) {
                            ThemeMode.SYSTEM -> "Follow system"
                            ThemeMode.LIGHT -> "Light"
                            ThemeMode.DARK -> "Dark"
                        },
                    )
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            AppIconSection(settings, policy, viewModel::setAppIcon, viewModel::setDiscreetText, viewModel::setHideLauncherIcon)
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            AppLockSection(effectiveAppLock(settings, policy), locked = policy.appLock != null, viewModel::setAppLock)
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            KillSwitchSection(settings, policy, system, viewModel::setKillSwitch, viewModel::setBlockOnStop)
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            NetworkRulesSection(effectiveNetworkRules(settings, policy), settings.networkRules, policy, viewModel::setNetworkRules)
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            Text("Filtering", style = MaterialTheme.typography.titleMedium)
            NavigationRow("Ad blocking", "Filtering DNS or local blocklists", onOpenAdBlock)
            NavigationRow("Firewall", "Block or allow traffic by app, address or port", onOpenFirewall)
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            Text("Troubleshooting", style = MaterialTheme.typography.titleMedium)
            NavigationRow("Connection history", "When the VPN connected, failed over or dropped, and why; share diagnostics", onOpenHistory)
            ManagedSection(policy, problems)
        }
    }
}

/** The app lock: the device's screen lock before opening the app or changing anything (app/AppLock.kt). */
@Composable
private fun AppLockSection(mode: AppLockMode, locked: Boolean, onMode: (AppLockMode) -> Unit) {
    val lock = LocalAppLock.current
    val available = lock.available
    Text("App lock", style = MaterialTheme.typography.titleMedium)
    Text("Asks for your fingerprint, face or screen lock.", style = MaterialTheme.typography.bodySmall)
    if (locked) Text("Set by your organization.", style = MaterialTheme.typography.bodySmall)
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
            Text(
                when (option) {
                    AppLockMode.OFF -> "Off"
                    AppLockMode.CHANGES -> "To change settings, profiles and sign-in details"
                    AppLockMode.OPEN -> "To open the app"
                },
            )
        }
    }
    Text(
        if (available) {
            "Locks again after a minute away from the app. With the first choice, connecting and switching don't ask; " +
                "widgets, the Quick Settings tile and the notification never ask."
        } else {
            "Set a screen lock (PIN, pattern or password) in Android settings first."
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
    Text("App icon", style = MaterialTheme.typography.titleMedium)
    if (hideLocked) Text("Set by your organization.", style = MaterialTheme.typography.bodySmall)
    SwitchRow("Hide from the home screen and app list", hidden, enabled = !hideLocked, onChange = onHide)
    if (hidden) {
        Text(
            "Pathfinder keeps running in the background. To open it: Android Settings → Apps → Pathfinder VPN → " +
                "the app's settings link, a long press on its Quick Settings tile, or its notification.",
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
            Text(if (option == AppIcon.DEFAULT) option.label else "${option.label} (discreet)")
        }
    }
    Text(
        "The new icon appears once you leave the app; some launchers take a few more seconds.",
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
                label = { Text("Notification text") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { onText(text) }, enabled = text != settings.discreetNotificationText) { Text("Save") }
        }
        Text(
            "While connected, Android always shows a key icon in the status bar and the app's real name in its VPN settings.",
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
) {
    val context = LocalContext.current
    val killSwitch = effectiveKillSwitch(settings, policy)
    val locked = policy.killSwitch == KillSwitchMode.ON_LOCKED
    Text("Kill switch", style = MaterialTheme.typography.titleMedium)
    SwitchRow("Block traffic while reconnecting or failing over", killSwitch, enabled = !locked, onChange = onKillSwitch)
    if (locked) Text("Set by your organization.", style = MaterialTheme.typography.bodySmall)
    val blockLocked = policy.blockOnStop != null
    SwitchRow(
        "Stay blocked when no profile works, until you disconnect",
        effectiveBlockOnStop(settings, policy),
        enabled = killSwitch && !blockLocked,
        onChange = onBlockOnStop,
    )
    if (blockLocked) Text("Set by your organization.", style = MaterialTheme.typography.bodySmall)

    Text("System VPN settings", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
    Text(
        when (system) {
            null -> "Always-on VPN and \"Block connections without VPN\" are shown once the VPN has run."
            else -> listOf(
                if (system.alwaysOn) "Always-on VPN: on" else "Always-on VPN: off",
                if (system.lockdown) "Block connections without VPN: on" else "Block connections without VPN: off",
            ).joinToString("\n")
        },
    )
    if (system?.lockdown != true) {
        Text(
            "The strongest protection: Android blocks all traffic whenever the VPN is down, even if this app stops.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) {
        Text("Open Android VPN settings")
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
    if (!policy.isManaged && problems.isEmpty()) return
    HorizontalDivider(Modifier.padding(vertical = 16.dp))
    Text("Managed by your organization", style = MaterialTheme.typography.titleMedium)
    policy.describe().forEach { Text(it, modifier = Modifier.padding(top = 4.dp)) }
    problems.forEach {
        Text("Ignored: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
}

private fun ManagedPolicy.describe(): List<String> = listOfNotNull(
    "Profiles are provided by the MDM".takeIf { provisioningPayload != null },
    provisioningDirectory?.let { "Provisioning folder: $it" },
    provisioningSigningKey?.let { "Folder files must be signed by your organization" },
    deleteAfterImport?.let { if (it) "Imported files are deleted" else "Imported files are kept in processed/" },
    defaultTarget?.let { "Default connection: ${it.key}" },
    "Connects automatically after a restart".takeIf { autoConnectOnBoot },
    "Adding profiles is not allowed".takeUnless { allowUserProfiles },
    "Switching profiles is not allowed".takeUnless { allowProfileSwitch },
    "Disconnecting is not allowed".takeUnless { allowUserDisconnect },
    allowedProtocols?.let { protocols -> "Allowed protocols: " + protocols.sorted().joinToString { it.label() } },
    theme?.let { "Theme: ${it.name.lowercase()}" },
    killSwitch?.let {
        when (it) {
            KillSwitchMode.OFF -> "Kill switch initially off"
            KillSwitchMode.ON -> "Kill switch initially on"
            KillSwitchMode.ON_LOCKED -> "Kill switch always on"
        }
    },
    blockOnStop?.let { if (it) "Stays blocked when no profile works" else "Never stays blocked after a failure" },
    hideLauncherIcon?.let { if (it) "Hidden from the home screen and app list" else "Always shown on the home screen" },
    appLock?.let {
        when (it) {
            AppLockMode.OFF -> "App lock off"
            AppLockMode.CHANGES -> "App lock before changes"
            AppLockMode.OPEN -> "App lock before opening the app"
        }
    },
    autoConnectUntrustedWifi?.let { if (it) "Connects on untrusted Wi-Fi" else "Never connects by itself on Wi-Fi" },
    autoConnectMobileData?.let { if (it) "Connects on mobile data" else "Never connects by itself on mobile data" },
    disconnectOnTrustedWifi?.let { if (it) "Disconnects on trusted Wi-Fi" else "Stays connected on trusted Wi-Fi" },
    trustedWifiSsids?.let { "Trusted Wi-Fi: ${it.joinToString()}" },
    splitTunnelAppMode?.let {
        when (it) {
            SplitTunnel.AppMode.ALL -> "Every app uses the VPN"
            SplitTunnel.AppMode.INCLUDE_ONLY -> "Only these apps use the VPN: ${splitTunnelPackages.joinToString()}"
            SplitTunnel.AppMode.EXCLUDE -> "These apps bypass the VPN: ${splitTunnelPackages.joinToString()}"
        }
    },
    excludedRoutes.takeIf { it.isNotEmpty() }?.let { "Addresses outside the VPN: ${it.joinToString()}" },
    "LAN access allowed".takeIf { allowLan },
    healthCheckUrl?.let { "Health check: $it" },
    failoverConnectTimeoutSec?.let { "$it s per connection attempt" },
    appIcon?.let { "App icon: ${it.label}" },
    dnsFilterMode?.let {
        when (it) {
            DnsFilterMode.OFF -> "Ad blocking off"
            DnsFilterMode.UPSTREAM -> "Ad blocking with a filtering DNS"
            DnsFilterMode.LOCAL -> "Ad blocking with local blocklists"
        }
    },
    dnsFilterUpstream.takeIf { it.isNotEmpty() }?.let { "Filtering DNS: ${it.joinToString()}" },
    dnsBlocklistUrls.takeIf { it.isNotEmpty() }?.let { "Blocklists: ${it.joinToString()}" },
    dnsBlockDoh?.let { if (it) "DNS-over-HTTPS servers blocked" else "DNS-over-HTTPS servers not blocked" },
    firewallRules.takeIf { it.isNotEmpty() }?.let { "${it.size} firewall rules" },
)
