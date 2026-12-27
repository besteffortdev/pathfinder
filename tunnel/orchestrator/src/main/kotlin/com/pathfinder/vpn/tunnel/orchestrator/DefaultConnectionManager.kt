package com.pathfinder.vpn.tunnel.orchestrator

import com.pathfinder.vpn.core.database.FailoverGroupRepository
import com.pathfinder.vpn.core.database.ProfileRepository
import com.pathfinder.vpn.core.model.ConnectTarget
import com.pathfinder.vpn.core.model.ConnectionEvent
import com.pathfinder.vpn.core.model.FailoverPolicy
import com.pathfinder.vpn.core.model.HealthCheck
import com.pathfinder.vpn.core.model.NetworkOptions
import com.pathfinder.vpn.core.model.Profile
import com.pathfinder.vpn.core.model.TunnelState
import com.pathfinder.vpn.core.model.label
import com.pathfinder.vpn.core.model.target
import com.pathfinder.vpn.tunnel.api.EngineRegistry
import com.pathfinder.vpn.tunnel.api.EngineState
import com.pathfinder.vpn.tunnel.api.SignInPrompts
import com.pathfinder.vpn.tunnel.api.TunnelEngine
import com.pathfinder.vpn.tunnel.api.untilTransportLoss
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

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
    private val log: ConnectionRecorder,
    private val prompts: SignInPrompts,
    private val systemVpn: SystemVpnStatus,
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

    override fun keepTarget() {
        if (pending == null) pending = _state.value.target
    }

    override fun disconnect() = end(null)

    override fun revoked() = end("Android stopped the VPN: another VPN app started, or its permission was withdrawn")

    private fun end(why: String?) {
        if (_state.value.active) log.record(ConnectionEvent.Kind.DISCONNECTED, null, null, why)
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
        var policy = policies.current()
        // Android never restarts an always-on VPN that stopped by itself: keep trying instead.
        val alwaysOn = systemVpn.state.value?.alwaysOn == true
        // Nothing pending: always-on, boot or the QS tile started the service.
        var target = pending.also { pending = null } ?: defaults.defaultTarget()
        if (target == null) {
            target = awaitDefault(alwaysOn || policy.alwaysReconnect)
            // Provisioning may have delivered settings together with the first profile.
            policy = policies.current()
        }
        var lastProfileId = (target as? ConnectTarget.Single)?.profileId
        var holdUntilConnected = wasProtected
        // Set once a relayed profile has connected: recovery may not fall back to a direct one.
        var requireRelay = false
        var knownDefault = defaults.defaultTarget()
        var retries = 0
        var plan: Result<Plan>
        var reason: String
        while (true) {
            plan = target?.let { plan(it, policy) } ?: Result.failure(IllegalStateException("No connect target"))
            if (retries == 0) log.record(ConnectionEvent.Kind.STARTED, null, plan.getOrNull()?.label, null)
            // The profiles were edited since: with no relay left, the constraint could never be met.
            if (requireRelay && plan.getOrNull()?.profiles?.none { it.usesRelay } == true) requireRelay = false
            val retrying = policy.alwaysReconnect
            var link: SessionLink? = null
            reason = plan.fold(
                onSuccess = {
                    val report = { state: TunnelState ->
                        lastProfileId = state.profileId() ?: lastProfileId
                        _state.value = if (state is TunnelState.Connecting && requireRelay && holdUntilConnected) {
                            state.copy(reconnecting = true)
                        } else state
                    }
                    val events = { kind: ConnectionEvent.Kind, profile: String?, detail: String? ->
                        log.record(kind, profile, it.groupName.takeIf { kind == ConnectionEvent.Kind.CONNECTED }, detail)
                    }
                    // Always reconnect: each failed round comes back here, so a changed profile or target is read again.
                    val failover = when {
                        retrying -> it.policy.copy(loop = false)
                        alwaysOn -> it.policy.copy(loop = true)
                        else -> it.policy
                    }
                    FailoverController(SessionLink(tun, policy, failover, holdUntilConnected, requireRelay).also { l -> link = l }, report, events = events)
                        .run(it.profiles, it.groupId, failover, it.check, keepTryingOnceConnected = !retrying && it.groupId == null)
                },
                onFailure = { it.message ?: "Cannot connect" },
            )
            stopEngine()
            link?.let {
                holdUntilConnected = it.holdUntilConnected
                requireRelay = it.requireRelay
            }
            if (!retrying) break
            retries++
            log.record(ConnectionEvent.Kind.RETRYING, null, null, reason)
            if (policy.killSwitch || holdUntilConnected || lockdown()) {
                if (!tun.hold()) tun.block(blockingConfig(plan.getOrNull()?.profiles?.first()?.network ?: NetworkOptions(), policy))
            } else {
                tun.release()
            }
            val shown = lastProfileId ?: plan.getOrNull()?.profiles?.first()?.id ?: (target as? ConnectTarget.Single)?.profileId
            _state.value = TunnelState.Connecting(shown.orEmpty(), retries, (target as? ConnectTarget.Group)?.groupId, "$reason (trying again in ${RETRY_DELAY.inWholeSeconds} s)", reconnecting = requireRelay)
            delay(RETRY_DELAY)
            // A new provisioning payload may have changed the profiles or the default target meanwhile.
            policy = policies.current()
            val default = defaults.defaultTarget() ?: continue
            // After a relayed session only a default changed since it started replaces the target, never the old one.
            if (!requireRelay || default != knownDefault) {
                if (default != target) requireRelay = false
                target = default
            }
            knownDefault = default
        }
        val profiles = plan.getOrNull()?.profiles
        // Stay blocked with the kill switch's "stay blocked", and when a switch from a working tunnel
        // never connected: the user asked for another tunnel, not for traffic to go out unprotected.
        val switchFailed = (wasProtected || requireRelay) && holdUntilConnected
        val stayBlocked = (policy.killSwitch && policy.blockOnStop) || switchFailed || lockdown()
        if (stayBlocked && (tun.hold() || profiles?.let { tun.block(blockingConfig(it.first().network, policy)); tun.hasTun } == true)) {
            _state.value = TunnelState.Blocking(reason)
            log.record(ConnectionEvent.Kind.BLOCKED, null, null, reason)
        } else {
            _state.value = TunnelState.Error(lastProfileId, reason)
            log.record(ConnectionEvent.Kind.GAVE_UP, null, null, reason)
            host.stop()
        }
    }

    /** Waits for a default target (an MDM's always-on start comes before the import): forever under always-on, else [TARGET_WAIT]. */
    private suspend fun awaitDefault(alwaysOn: Boolean): ConnectTarget? {
        log.record(ConnectionEvent.Kind.STARTED, null, null, "Nothing to connect to yet: waiting for a profile")
        return withTimeoutOrNull(if (alwaysOn) Duration.INFINITE else TARGET_WAIT) {
            defaults.changes.onStart { emit(Unit) }.map { defaults.defaultTarget() }.filterNotNull().first()
        }
    }

    private class Plan(
        val profiles: List<Profile>,
        val groupId: String?,
        val policy: FailoverPolicy,
        val check: HealthCheck,
        val groupName: String?,
    ) {
        val label: String get() = groupName ?: profiles.first().name
    }

    private suspend fun plan(target: ConnectTarget, policy: TunnelPolicy): Result<Plan> {
        fun fail(message: String) = Result.failure<Plan>(IllegalStateException(message))
        fun problem(profile: Profile) = when {
            !profile.enabled -> "${profile.name} is disabled"
            policy.allowedProtocols?.contains(profile.protocol) == false -> "${profile.protocol.label()} is not allowed by your organization"
            engines[profile.protocol] == null -> "No engine for ${profile.protocol.label()} yet"
            else -> engines.edition.rejection(profile)
        }
        var groupName: String? = null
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
                groupName = group.name
                Triple(usable, group.id, group.policy)
            }
        }
        val effective = groupPolicy.copy(connectTimeoutSec = policy.connectTimeoutSec ?: groupPolicy.connectTimeoutSec)
        val check = policy.healthCheckUrl?.let { HealthCheck.HttpProbe(it) } ?: groupPolicy.healthCheck
        return Result.success(Plan(members, groupId, effective, check, groupName))
    }

    private suspend fun stop() = mutex.withLock {
        stopEngine()
        // Keep an error visible until the next connect attempt.
        if (_state.value !is TunnelState.Error) _state.value = TunnelState.Disconnected
    }

    /** The system's "Block connections without VPN", read again (it changes without notice). */
    private fun lockdown(): Boolean {
        systemVpn.refresh()
        return systemVpn.state.value?.lockdown == true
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
        var holdUntilConnected: Boolean,
        var requireRelay: Boolean,
    ) : Link {
        override fun networkAvailable() = network.available.value

        override fun waitingForUser() = prompts.pending.value != null

        // Kept out of the tunnel: unprotected sockets would go through it whenever a tun is up.
        override suspend fun latencies(profiles: List<Profile>): List<Duration?> {
            val eligible = if (requireRelay) profiles.filter { it.usesRelay } else profiles
            val timer = ServerTimer({ fd -> tun.protect(fd) || !tun.hasTun }, tun::resolve)
            val times = eligible.map { it.id }.zip(timer.time(eligible)).toMap()
            return profiles.map { times[it.id] }
        }

        override suspend fun awaitNetwork() {
            network.available.first { it }
        }

        override suspend fun connect(profile: Profile, check: HealthCheck): Result<Unit> {
            if (requireRelay && !profile.usesRelay) {
                return Result.failure(IllegalStateException("Recovery requires a WebSocket relay"))
            }
            if (requireRelay && tun.hasTun) holdUntilConnected = true
            stopEngine()
            // The old tun has no engine behind it any more. Either way, the next engine resolves
            // and reaches its server outside the tunnel.
            // Holding the old tun in place saves one swap of tuns, each a moment that can leak DNS.
            // Under lockdown a released tun lets nothing through but Android's resolver still answers
            // apps over the underlying network (seen on a phone): hold there too.
            if (policy.killSwitch || holdUntilConnected || lockdown()) {
                if (!tun.hold()) tun.block(blockingConfig(profile.network, policy))
            } else {
                tun.release()
            }
            val engine = engines[profile.protocol] ?: return Result.failure(IllegalStateException("No engine for ${profile.protocol.label()}"))
            this@DefaultConnectionManager.engine = engine
            return try {
                engine.start(profile, ProfileTun(tun, profile.network, policy)).onFailure {
                    stopEngine()
                    return Result.failure(it)
                }
                // Probes sent before the new routes are in place may go out over Wi-Fi or mobile data.
                check(!profile.usesRelay || engine.transportLoss != null) { "Missing WebSocket loss monitor" }
                engine.untilTransportLoss({ error(it) }) {
                    check(tun.awaitRoutes()) { "Android did not confirm the VPN routes" }
                    health.verify(engine, check)
                    if (profile.usesRelay) {
                        check(tun.awaitDataPath()) { "No return traffic through the VPN tunnel" }
                        (engine.state.value as? EngineState.Failed)?.let { error(it.reason) }
                    }
                }
                holdUntilConnected = false
                if (profile.usesRelay) requireRelay = true
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                if (profile.usesRelay && holdUntilConnected) {
                    // A failed or timed-out replacement must not carry packets during backoff.
                    if (!tun.hold()) tun.block(blockingConfig(profile.network, policy))
                    stopEngine()
                }
            }
        }

        override suspend fun monitor(profile: Profile, check: HealthCheck): String {
            val active = engine ?: return "The tunnel stopped"
            val reason = active.untilTransportLoss({ it }) {
                health.watch(
                    active, check,
                    every = failover.checkIntervalSec.coerceAtLeast(MIN_CHECK_INTERVAL_SEC).seconds,
                    failuresAllowed = failover.failuresBeforeLost.coerceAtLeast(1),
                    failed = { log.record(ConnectionEvent.Kind.HEALTH_CHECK_FAILED, profile.name, null, it) },
                )
            }
            if (profile.usesRelay) {
                holdUntilConnected = true
                val previous = _state.value as? TunnelState.Connected
                _state.value = TunnelState.Connecting(profile.id, 0, previous?.groupId, reason, reconnecting = true)
                // Keep the VPN routes even if the network is down and the controller has to wait.
                if (!tun.hold()) tun.block(blockingConfig(profile.network, policy))
                stopEngine()
            }
            return reason
        }
    }
}

/** How long a start without a target waits for one when the VPN is not always-on. */
private val TARGET_WAIT = 15.seconds

/** Always reconnect: the pause after a failed round before the target is planned again. */
internal val RETRY_DELAY = 10.seconds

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

    @Binds
    abstract fun connectionRecorder(impl: ConnectionLog): ConnectionRecorder
}

/** A session runs: connecting, connected, failing over or blocking. */
private val TunnelState.active: Boolean
    get() = this !is TunnelState.Disconnected && this !is TunnelState.Error
