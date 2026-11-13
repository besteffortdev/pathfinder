package com.example.pathfinder_vpn.tunnel.orchestrator

import com.example.pathfinder_vpn.core.database.FailoverGroupRepository
import com.example.pathfinder_vpn.core.database.ProfileRepository
import com.example.pathfinder_vpn.core.model.ConnectTarget
import com.example.pathfinder_vpn.core.model.FailoverPolicy
import com.example.pathfinder_vpn.core.model.HealthCheck
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.TunnelState
import com.example.pathfinder_vpn.core.model.label
import com.example.pathfinder_vpn.tunnel.api.EngineRegistry
import com.example.pathfinder_vpn.tunnel.api.TunnelEngine
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Runs one session at a time: a target becomes a plan (a group, or a group of one) that the
 * [FailoverController] drives until it fails for good or the session is cancelled.
 * All transitions go through [mutex].
 */
@Singleton
internal class DefaultConnectionManager @Inject constructor(
    private val engines: EngineRegistry,
    private val profiles: ProfileRepository,
    private val groups: FailoverGroupRepository,
    private val host: TunnelHost,
    private val defaults: DefaultTargetSource,
    private val policies: TunnelPolicySource,
    private val health: HealthMonitor,
    private val network: NetworkMonitor,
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

    /** Runs for the whole session: returns only after a final failure. */
    override suspend fun start(tun: HostTun) = mutex.withLock {
        stopEngine()
        // A switch, or a restart for new filter settings: traffic was protected and stays so.
        val wasProtected = tun.hasTun
        val policy = policies.current()
        // Nothing pending: always-on or the QS tile started the service.
        val target = pending.also { pending = null } ?: defaults.defaultTarget()
        val plan = target?.let { plan(it, policy) } ?: Result.failure(IllegalStateException("No connect target"))
        var lastProfileId = (target as? ConnectTarget.Single)?.profileId
        val reason = plan.fold(
            onSuccess = {
                val report = { state: TunnelState ->
                    lastProfileId = state.profileId() ?: lastProfileId
                    _state.value = state
                }
                FailoverController(SessionLink(tun, policy, it.policy, wasProtected), report)
                    .run(it.profiles, it.groupId, it.policy, it.check, keepTryingOnceConnected = it.groupId == null)
            },
            onFailure = { it.message ?: "Cannot connect" },
        )
        stopEngine()
        val profiles = plan.getOrNull()?.profiles
        if (policy.killSwitch && policy.blockOnStop && profiles != null) {
            tun.block(blockingConfig(profiles.first().network, policy))
            _state.value = TunnelState.Blocking(reason)
        } else {
            _state.value = TunnelState.Error(lastProfileId, reason)
            host.stop()
        }
    }

    private class Plan(val profiles: List<Profile>, val groupId: String?, val policy: FailoverPolicy, val check: HealthCheck)

    private suspend fun plan(target: ConnectTarget, policy: TunnelPolicy): Result<Plan> {
        fun fail(message: String) = Result.failure<Plan>(IllegalStateException(message))
        fun problem(profile: Profile) = when {
            !profile.enabled -> "${profile.name} is disabled"
            policy.allowedProtocols?.contains(profile.protocol) == false -> "${profile.protocol.label()} is not allowed by your organization"
            engines[profile.protocol] == null -> "No engine for ${profile.protocol.label()} yet"
            else -> null
        }
        val (members, groupId, groupPolicy) = when (target) {
            is ConnectTarget.Single -> {
                val profile = profiles.get(target.profileId) ?: return fail("Profile not found")
                problem(profile)?.let { return fail(it) }
                Triple(listOf(profile), null, FailoverPolicy(loop = false))
            }
            is ConnectTarget.Group -> {
                val group = groups.get(target.groupId) ?: return fail("Failover group not found")
                val usable = group.profileIds.mapNotNull { profiles.get(it) }.filter { problem(it) == null }
                if (usable.isEmpty()) return fail("${group.name} has no profile that can connect")
                Triple(usable, group.id, group.policy)
            }
        }
        val effective = groupPolicy.copy(connectTimeoutSec = policy.connectTimeoutSec ?: groupPolicy.connectTimeoutSec)
        val check = policy.healthCheckUrl?.let { HealthCheck.HttpProbe(it) } ?: groupPolicy.healthCheck
        return Result.success(Plan(members, groupId, effective, check))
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

    /** Runs under [mutex], inside [start]. */
    private inner class SessionLink(
        private val tun: HostTun,
        private val policy: TunnelPolicy,
        private val failover: FailoverPolicy,
        /**
         * Block between attempts until a profile connects, even without the kill switch: a switch
         * from a working tunnel must not leak while the new one comes up. Afterwards reconnects
         * follow the kill switch setting; a final failure still releases the tun without it.
         */
        private var holdUntilConnected: Boolean,
    ) : Link {
        override fun networkAvailable() = network.available.value

        override suspend fun awaitNetwork() {
            network.available.first { it }
        }

        override suspend fun connect(profile: Profile, check: HealthCheck): Result<Unit> {
            stopEngine()
            // The old tun has no engine behind it any more. Either way, the next engine resolves
            // and reaches its server outside the tunnel.
            if (policy.killSwitch || holdUntilConnected) tun.block(blockingConfig(profile.network, policy)) else tun.release()
            val engine = engines[profile.protocol] ?: return Result.failure(IllegalStateException("No engine for ${profile.protocol.label()}"))
            this@DefaultConnectionManager.engine = engine
            engine.start(profile, ProfileTun(tun, profile.network, policy)).onFailure {
                stopEngine()
                return Result.failure(it)
            }
            return try {
                health.verify(engine, check)
                holdUntilConnected = false
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

        override suspend fun monitor(profile: Profile, check: HealthCheck): String =
            health.watch(
                engine ?: return "The tunnel stopped",
                check,
                every = failover.checkIntervalSec.coerceAtLeast(MIN_CHECK_INTERVAL_SEC).seconds,
                failuresAllowed = failover.failuresBeforeLost.coerceAtLeast(1),
            )
    }
}

/** A check can take up to 10 s; more often than this would overlap. */
private const val MIN_CHECK_INTERVAL_SEC = 5

private fun TunnelState.profileId(): String? = when (this) {
    is TunnelState.Connecting -> profileId
    is TunnelState.Connected -> profileId
    is TunnelState.FailingOver -> toProfileId
    else -> null
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class OrchestratorModule {
    @Binds
    abstract fun connectionManager(impl: DefaultConnectionManager): ConnectionManager

    @Binds
    abstract fun tunnelSession(impl: DefaultConnectionManager): TunnelSession

    @Binds
    abstract fun healthMonitor(impl: DefaultHealthMonitor): HealthMonitor
}
