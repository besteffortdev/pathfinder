package com.pathfinder.vpn.widget

import android.content.Context
import android.util.Log
import androidx.glance.appwidget.updateAll
import com.pathfinder.vpn.config.managed.ManagedPolicyRepository
import com.pathfinder.vpn.core.database.FailoverGroupRepository
import com.pathfinder.vpn.core.database.ProfileRepository
import com.pathfinder.vpn.core.datastore.SettingsRepository
import com.pathfinder.vpn.tunnel.orchestrator.ConnectionManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@Singleton
class WidgetData @Inject internal constructor(
    val connectionManager: ConnectionManager,
    val settings: SettingsRepository,
    val policy: ManagedPolicyRepository,
    profiles: ProfileRepository,
    groups: FailoverGroupRepository,
) {
    val state: Flow<WidgetState> = combine(
        connectionManager.state, profiles.observeAll(), groups.observeAll(), settings.settings, policy.policy,
    ) { tunnel, list, groupList, settings, policy -> widgetState(tunnel, list, groupList, settings, policy) }
        .distinctUntilChanged()
}

/** Redraws the widgets on every change (design 10.3); started with the app, so a new process replaces what an old one drew. */
@Singleton
class WidgetUpdater @Inject internal constructor(
    @ApplicationContext private val context: Context,
    private val data: WidgetData,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun start() {
        scope.launch {
            data.state.conflate().collect {
                try {
                    StatusWidget().updateAll(context)
                    ControlWidget().updateAll(context)
                    ProfilesWidget().updateAll(context)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) { // a widget host problem must not end the updates
                    Log.w("WidgetUpdater", "update failed: ${e.message}")
                }
            }
        }
    }
}

/** Widgets and their actions are created by the system, outside Hilt. */
@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface WidgetEntryPoint {
    fun widgetData(): WidgetData
}

internal fun Context.widgetData(): WidgetData =
    EntryPointAccessors.fromApplication(applicationContext, WidgetEntryPoint::class.java).widgetData()
