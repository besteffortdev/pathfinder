package com.pathfinder.vpn.core.datastore

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pathfinder.vpn.core.model.AppIcon
import com.pathfinder.vpn.core.model.AppLockMode
import com.pathfinder.vpn.core.model.AppSettings
import com.pathfinder.vpn.core.model.ConnectTarget
import com.pathfinder.vpn.core.model.DnsFilterSettings
import com.pathfinder.vpn.core.model.NetworkRules
import com.pathfinder.vpn.core.model.ThemeMode
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json

private val Context.dataStore by preferencesDataStore("settings")
private val THEME = stringPreferencesKey("theme")
private val DEFAULT_TARGET = stringPreferencesKey("default_profile") // name kept from when it held a profile id
private val DELETE_IMPORTED = booleanPreferencesKey("delete_imported_files")
private val PROVISIONING_TREE = stringPreferencesKey("provisioning_tree_uri")
private val APPLIED_MANAGED_DEFAULT = stringPreferencesKey("applied_managed_default")
private val KILL_SWITCH = booleanPreferencesKey("kill_switch")
private val BLOCK_ON_STOP = booleanPreferencesKey("block_on_stop")
private val ALWAYS_RECONNECT = booleanPreferencesKey("always_reconnect")
private val APPLIED_MANAGED_KILL_SWITCH = stringPreferencesKey("applied_managed_kill_switch")
private val APP_ICON = stringPreferencesKey("app_icon")
private val DISCREET_TEXT = stringPreferencesKey("discreet_notification_text")
private val HIDE_LAUNCHER = booleanPreferencesKey("hide_launcher_icon")
private val DNS_FILTER = stringPreferencesKey("dns_filter")
private val APP_LOCK = stringPreferencesKey("app_lock")
private val NETWORK_RULES = stringPreferencesKey("network_rules")
private val FIREWALL_BLOCK_BY_DEFAULT = booleanPreferencesKey("firewall_block_by_default")
private val ADJUST_PACKET_SIZE = booleanPreferencesKey("adjust_packet_size")
private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

@Singleton
class SettingsRepository @Inject constructor(@ApplicationContext private val context: Context) {
    val settings: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        AppSettings(
            theme = ThemeMode.entries.firstOrNull { it.name == prefs[THEME] } ?: AppSettings().theme,
            appIcon = AppIcon.entries.firstOrNull { it.name == prefs[APP_ICON] } ?: AppIcon.DEFAULT,
            hideLauncherIcon = prefs[HIDE_LAUNCHER] ?: false,
            discreetNotificationText = prefs[DISCREET_TEXT] ?: AppSettings.DEFAULT_DISCREET_TEXT,
            // A bare id was stored before failover groups existed.
            defaultTarget = prefs[DEFAULT_TARGET]?.let { ConnectTarget.parse(it) ?: ConnectTarget.Single(it) },
            deleteImportedFiles = prefs[DELETE_IMPORTED] ?: true,
            provisioningTreeUri = prefs[PROVISIONING_TREE],
            appliedManagedDefault = prefs[APPLIED_MANAGED_DEFAULT],
            killSwitch = prefs[KILL_SWITCH] ?: false,
            blockOnStop = prefs[BLOCK_ON_STOP] ?: false,
            alwaysReconnect = prefs[ALWAYS_RECONNECT] ?: false,
            appliedManagedKillSwitch = prefs[APPLIED_MANAGED_KILL_SWITCH],
            dnsFilter = prefs[DNS_FILTER]?.let { runCatching { json.decodeFromString(DnsFilterSettings.serializer(), it) }.getOrNull() }
                ?: DnsFilterSettings(),
            firewallBlockByDefault = prefs[FIREWALL_BLOCK_BY_DEFAULT] ?: false,
            adjustPacketSize = prefs[ADJUST_PACKET_SIZE] ?: true,
            appLock = AppLockMode.entries.firstOrNull { it.name == prefs[APP_LOCK] } ?: AppLockMode.OFF,
            networkRules = prefs[NETWORK_RULES]?.let { runCatching { json.decodeFromString(NetworkRules.serializer(), it) }.getOrNull() }
                ?: NetworkRules(),
        )
    }

    suspend fun setNetworkRules(rules: NetworkRules) {
        context.dataStore.edit { it[NETWORK_RULES] = json.encodeToString(NetworkRules.serializer(), rules) }
    }

    suspend fun setFirewallBlockByDefault(block: Boolean) {
        context.dataStore.edit { it[FIREWALL_BLOCK_BY_DEFAULT] = block }
    }

    suspend fun setDnsFilter(settings: DnsFilterSettings) {
        context.dataStore.edit { it[DNS_FILTER] = json.encodeToString(DnsFilterSettings.serializer(), settings) }
    }

    suspend fun setAppliedManagedDefault(key: String?) = setOrRemove(APPLIED_MANAGED_DEFAULT, key)

    suspend fun setAppliedManagedKillSwitch(value: String?) = setOrRemove(APPLIED_MANAGED_KILL_SWITCH, value)

    suspend fun setDeleteImportedFiles(delete: Boolean) {
        context.dataStore.edit { it[DELETE_IMPORTED] = delete }
    }

    suspend fun setProvisioningTreeUri(uri: String) {
        context.dataStore.edit { it[PROVISIONING_TREE] = uri }
    }

    suspend fun setDefaultTarget(target: ConnectTarget) {
        context.dataStore.edit { it[DEFAULT_TARGET] = target.key }
    }

    suspend fun setKillSwitch(enabled: Boolean) {
        context.dataStore.edit { it[KILL_SWITCH] = enabled }
    }

    suspend fun setAdjustPacketSize(enabled: Boolean) {
        context.dataStore.edit { it[ADJUST_PACKET_SIZE] = enabled }
    }

    suspend fun setAlwaysReconnect(enabled: Boolean) {
        context.dataStore.edit { it[ALWAYS_RECONNECT] = enabled }
    }

    suspend fun setBlockOnStop(enabled: Boolean) {
        context.dataStore.edit { it[BLOCK_ON_STOP] = enabled }
    }

    suspend fun setTheme(mode: ThemeMode) {
        context.dataStore.edit { it[THEME] = mode.name }
    }

    suspend fun setAppIcon(icon: AppIcon) {
        context.dataStore.edit { it[APP_ICON] = icon.name }
    }

    suspend fun setAppLock(mode: AppLockMode) {
        context.dataStore.edit { it[APP_LOCK] = mode.name }
    }

    suspend fun setHideLauncherIcon(hide: Boolean) {
        context.dataStore.edit { it[HIDE_LAUNCHER] = hide }
    }

    /** Blank restores the default text. */
    suspend fun setDiscreetNotificationText(text: String) = setOrRemove(DISCREET_TEXT, text.trim().ifEmpty { null })

    private suspend fun setOrRemove(key: Preferences.Key<String>, value: String?) {
        context.dataStore.edit { if (value == null) it.remove(key) else it[key] = value }
    }
}
