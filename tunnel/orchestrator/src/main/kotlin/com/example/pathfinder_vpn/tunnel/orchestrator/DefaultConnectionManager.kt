package com.example.pathfinder_vpn.tunnel.orchestrator

import com.example.pathfinder_vpn.core.database.ProfileRepository
import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.TunnelState
import com.example.pathfinder_vpn.tunnel.api.EngineRegistry
import com.example.pathfinder_vpn.tunnel.api.TunFdProvider
import com.example.pathfinder_vpn.tunnel.api.TunnelEngine
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Single profile, single attempt. All transitions go through [mutex].
 * FailoverController, HealthMonitor and KillSwitch plug in here in Phase 4.
 */
@Singleton
internal class DefaultConnectionManager @Inject constructor(
    private val engines: EngineRegistry,
    private val profiles: ProfileRepository,
    private val host: TunnelHost,
    private val defaults: DefaultTargetSource,
) : ConnectionManager, TunnelSession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private val _state = MutableStateFlow<TunnelState>(TunnelState.Disconnected)
    override val state: StateFlow<TunnelState> = _state.asStateFlow()

    @Volatile private var pending: ConnectTarget? = null
    private var engine: TunnelEngine? = null

    override fun connect(target: ConnectTarget) {
        pending = target
        host.start()
    }

    override fun connectDefault() {
        pending = null
        host.start()
    }

    override fun disconnect() {
        // Stopping the host first cancels an in-flight start(), which releases the mutex for stop().
        host.stop()
        hostDestroyed()
    }

    override fun hostDestroyed() {
        scope.launch { stop() }
    }

    override suspend fun start(tun: TunFdProvider) = mutex.withLock {
        stopEngine()
        val error = startEngine(tun) ?: return@withLock
        _state.value = error
        host.stop()
    }

    private suspend fun startEngine(tun: TunFdProvider): TunnelState.Error? {
        // Nothing pending: always-on or the QS tile started the service.
        val target = pending.also { pending = null } ?: defaults.defaultTarget()
            ?: return TunnelState.Error(null, "No connect target")
        val profileId = when (target) {
            is ConnectTarget.Single -> target.profileId
            is ConnectTarget.Group -> return TunnelState.Error(null, "Failover groups arrive in Phase 4")
        }
        val profile = profiles.get(profileId) ?: return TunnelState.Error(profileId, "Profile not found")
        val engine = engines[profile.protocol]
            ?: return TunnelState.Error(profileId, "No engine for ${profile.protocol}")

        _state.value = TunnelState.Connecting(profileId, attempt = 1, groupId = null)
        this.engine = engine
        engine.start(profile, ProfileTun(tun, profile.network)).onFailure {
            stopEngine()
            return TunnelState.Error(profileId, it.message ?: "Engine failed to start")
        }
        _state.value = TunnelState.Connected(profileId, since = Instant.now(), groupId = null)
        return null
    }

    private suspend fun stop() = mutex.withLock {
        stopEngine()
        // Keep an error visible until the next connect attempt.
        if (_state.value !is TunnelState.Error) _state.value = TunnelState.Disconnected
    }

    private suspend fun stopEngine() {
        engine?.stop()
        engine = null
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class OrchestratorModule {
    @Binds
    abstract fun connectionManager(impl: DefaultConnectionManager): ConnectionManager

    @Binds
    abstract fun tunnelSession(impl: DefaultConnectionManager): TunnelSession

    @Binds
    abstract fun defaultTarget(impl: StoredDefaultTarget): DefaultTargetSource
}
