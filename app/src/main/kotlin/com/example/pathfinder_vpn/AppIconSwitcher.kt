package com.example.pathfinder_vpn

import com.example.pathfinder_vpn.core.designsystem.appString
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.example.pathfinder_vpn.config.managed.ManagedPolicyRepository
import com.example.pathfinder_vpn.core.datastore.SettingsRepository
import com.example.pathfinder_vpn.core.model.AppIcon
import com.example.pathfinder_vpn.core.model.effectiveLauncherIcon
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps exactly one launcher activity-alias enabled (design section 10.2): the user's choice in
 * Settings, or the one the managed policy forces. Runs from app start, so an MDM change applies
 * without opening the app; while the app is on screen the change waits until the user leaves it.
 */
@Singleton
class AppIconSwitcher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    private val policy: ManagedPolicyRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun start() {
        // Disabling the alias the app was opened from closes its task, so wait until no activity is visible.
        val visible = ProcessLifecycleOwner.get().lifecycle.currentStateFlow
            .map { it.isAtLeast(Lifecycle.State.STARTED) }
        scope.launch {
            combine(settings.settings, policy.policy, visible) { settings, policy, visible ->
                if (visible) null else Launcher(effectiveLauncherIcon(settings, policy))
            }.filterNotNull().distinctUntilChanged().collect { apply(it.icon) }
        }
    }

    /** icon null = hidden. */
    private data class Launcher(val icon: AppIcon?)

    /** [icon] null disables every alias: the app then opens from App info (the AppInfoEntry alias). */
    private fun apply(icon: AppIcon?) {
        val pm = context.packageManager
        // The new alias first, so the app is never without a launcher entry.
        val ordered = listOfNotNull(icon) + AppIcon.entries.filter { it != icon }
        for (each in ordered) {
            val component = ComponentName(context.packageName, alias(each))
            val wanted = if (each == icon) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            val current = pm.getComponentEnabledSetting(component).let {
                // DEFAULT means as in the manifest, where only the default alias is enabled.
                if (it != PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) it
                else if (each == AppIcon.DEFAULT) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
            if (current == wanted) continue
            pm.setComponentEnabledSetting(component, wanted, PackageManager.DONT_KILL_APP)
        }
        Log.i(TAG, "launcher icon: ${icon?.name?.lowercase() ?: "hidden"}")
    }

    private companion object {
        const val TAG = "AppIconSwitcher"

        /** The activity-alias names in AndroidManifest.xml. */
        fun alias(icon: AppIcon) = "com.example.pathfinder_vpn.Launcher" + when (icon) {
            AppIcon.DEFAULT -> appString(R.string.main_default)
            AppIcon.CALCULATOR -> appString(R.string.main_calculator)
            AppIcon.NOTES -> appString(R.string.main_notes)
            AppIcon.WEATHER -> appString(R.string.main_weather)
            AppIcon.PLAIN -> appString(R.string.main_plain)
        }
    }
}
