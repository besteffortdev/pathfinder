package com.example.pathfinder_vpn.core.datastore

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.pathfinder_vpn.core.model.AppSettings
import com.example.pathfinder_vpn.core.model.ThemeMode
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore("settings")
private val THEME = stringPreferencesKey("theme")
private val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
private val DEFAULT_PROFILE = stringPreferencesKey("default_profile")
private val DELETE_IMPORTED = booleanPreferencesKey("delete_imported_files")
private val PROVISIONING_TREE = stringPreferencesKey("provisioning_tree_uri")
private val APPLIED_MANAGED_DEFAULT = stringPreferencesKey("applied_managed_default")

@Singleton
class SettingsRepository @Inject constructor(@ApplicationContext private val context: Context) {
    val settings: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        AppSettings(
            theme = ThemeMode.entries.firstOrNull { it.name == prefs[THEME] } ?: ThemeMode.SYSTEM,
            dynamicColor = prefs[DYNAMIC_COLOR] ?: true,
            defaultProfileId = prefs[DEFAULT_PROFILE],
            deleteImportedFiles = prefs[DELETE_IMPORTED] ?: true,
            provisioningTreeUri = prefs[PROVISIONING_TREE],
            appliedManagedDefault = prefs[APPLIED_MANAGED_DEFAULT],
        )
    }

    suspend fun setAppliedManagedDefault(profileId: String?) {
        context.dataStore.edit { if (profileId == null) it.remove(APPLIED_MANAGED_DEFAULT) else it[APPLIED_MANAGED_DEFAULT] = profileId }
    }

    suspend fun setDeleteImportedFiles(delete: Boolean) {
        context.dataStore.edit { it[DELETE_IMPORTED] = delete }
    }

    suspend fun setProvisioningTreeUri(uri: String) {
        context.dataStore.edit { it[PROVISIONING_TREE] = uri }
    }

    suspend fun setDefaultProfile(profileId: String) {
        context.dataStore.edit { it[DEFAULT_PROFILE] = profileId }
    }

    suspend fun setTheme(mode: ThemeMode) {
        context.dataStore.edit { it[THEME] = mode.name }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        context.dataStore.edit { it[DYNAMIC_COLOR] = enabled }
    }
}
