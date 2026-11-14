package com.example.pathfinder_vpn

import android.content.Context
import com.example.pathfinder_vpn.core.database.ProfileRepository
import com.example.pathfinder_vpn.tunnel.api.EngineFiles
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Deletes an engine's per-profile state (a mesh identity) once its profile is gone, however it was deleted. */
@Singleton
class EngineFilesPruner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val profiles: ProfileRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start() {
        scope.launch {
            profiles.observeAll().map { list -> list.map { it.id }.toSet() }.distinctUntilChanged().collect { ids ->
                EngineFiles.prune(context, ids)
            }
        }
    }
}
