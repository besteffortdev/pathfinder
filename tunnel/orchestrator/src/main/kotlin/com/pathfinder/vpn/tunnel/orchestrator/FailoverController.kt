/*
 * Failover (design section 6.2): tries the profiles in order, each FailoverPolicy.retriesPerProfile
 * times within FailoverPolicy.connectTimeoutSec; backs off when a round fails (FailoverPolicy.loop);
 * reacts to a lost tunnel per FailoverPolicy.onRuntimeFailure; optionally fails back to a
 * higher-priority profile. A single profile is a group of one.
 */
package com.pathfinder.vpn.tunnel.orchestrator

import com.pathfinder.vpn.core.model.ConnectionEvent
import com.pathfinder.vpn.core.model.FailoverPolicy
import com.pathfinder.vpn.core.model.HealthCheck
import com.pathfinder.vpn.core.model.MemberOrder
import com.pathfinder.vpn.core.model.Profile
import com.pathfinder.vpn.core.model.RuntimeFailureAction
import com.pathfinder.vpn.core.model.TunnelState
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

internal val Profile.usesRelay: Boolean
    get() = network.transport != null

/** One tunnel at a time, as the failover controller drives it. */
internal interface Link {
    fun networkAvailable(): Boolean
    suspend fun awaitNetwork()

    /** Stops whatever runs, brings [profile] up and waits until [check] passes. The caller bounds the time. */
    suspend fun connect(profile: Profile, check: HealthCheck): Result<Unit>

    /** Suspends while the connected profile stays healthy; returns why it is not. */
    suspend fun monitor(profile: Profile, check: HealthCheck): String

    /** The engine waits for the user (a code, a web sign-in): that time doesn't count against the attempt. */
    fun waitingForUser(): Boolean = false

    /** How long each member's server takes to answer, timed outside the tunnel; null where it can't tell. */
    suspend fun latencies(profiles: List<Profile>): List<Duration?> = profiles.map { null }
}

/** Runs a failover group (design 6.2, see the file header); [run] returns only on a final failure, cancel it to disconnect. */
internal class FailoverController(
    private val link: Link,
    private val report: (TunnelState) -> Unit,
    private val now: () -> Instant = Instant::now,
    /** The connection history: (what happened, to which profile, why). */
    private val events: (ConnectionEvent.Kind, String?, String?) -> Unit = { _, _, _ -> },
) {
    private var attempt = 0
    private var lastError: String? = null

    /** [keepTryingOnceConnected]: after a first success, retry forever even when the policy does not loop. */
    suspend fun run(
        profiles: List<Profile>,
        groupId: String?,
        policy: FailoverPolicy,
        check: HealthCheck,
        keepTryingOnceConnected: Boolean = false,
    ): String {
        require(profiles.isNotEmpty())
        val all = profiles.indices.toList()
        val fastest = policy.order == MemberOrder.FASTEST && profiles.size > 1
        suspend fun firstOrder() = if (fastest) ranked(profiles, groupId) else all
        var order = firstOrder()
        var lost: Profile? = null
        var failedRounds = 0
        var everConnected = false
        while (true) {
            val index = round(profiles, order, groupId, policy, check, lost)
            if (index == null) {
                failedRounds++
                if (!policy.loop && !(keepTryingOnceConnected && everConnected)) return lastError ?: "Could not connect"
                delay(backoff(failedRounds))
                if (lost?.usesRelay != true) order = firstOrder()
                continue
            }
            val profile = profiles[index]
            everConnected = true
            failedRounds = 0
            attempt = 0
            lost = null
            report(TunnelState.Connected(profile.id, now(), groupId))
            events(ConnectionEvent.Kind.CONNECTED, profile.name, null)

            val result = watch(profiles, index, policy, check, fastest)
            if (result is WatchResult.Switch) {
                order = result.order
                continue
            }
            val why = (result as WatchResult.Lost).reason
            lastError = why
            events(ConnectionEvent.Kind.LOST, profile.name, why)
            lost = profile
            if (policy.onRuntimeFailure == RuntimeFailureAction.STOP) return why
            // A replacement WebSocket needs a fresh VPN session on the original profile first.
            order = when {
                profile.usesRelay -> listOf(index) + all.filter { it != index && profiles[it].usesRelay }
                policy.onRuntimeFailure == RuntimeFailureAction.RETRY_SAME -> all.map { (it + index) % all.size }
                else -> all.map { (it + index + 1) % all.size }
            }
        }
    }

    private sealed interface WatchResult {
        data class Lost(val reason: String) : WatchResult
        data class Switch(val order: List<Int>) : WatchResult
    }

    /** Keep one health monitor alive across comparisons so its failure count and timers survive. */
    private suspend fun watch(
        profiles: List<Profile>,
        index: Int,
        policy: FailoverPolicy,
        check: HealthCheck,
        fastest: Boolean,
    ): WatchResult {
        suspend fun monitor() = WatchResult.Lost(link.monitor(profiles[index], check))
        if (!policy.failBack || policy.failBackIntervalSec <= 0) return monitor()
        // A scheduled fail-back must obey the same transport constraint as a runtime loss.
        val candidates = profiles.indices.filter { !profiles[index].usesRelay || profiles[it].usesRelay }
        if (candidates.size < 2 || (!fastest && index == candidates.first())) return monitor()
        return coroutineScope {
            val health = async { monitor() }
            val switch = async {
                var next: List<Int>? = null
                while (next == null) {
                    delay(policy.failBackIntervalSec.seconds)
                    if (!link.networkAvailable()) continue
                    next = if (fastest) {
                        fasterOrder(candidates.map(profiles::get), candidates.indexOf(index))?.map(candidates::get)
                    } else {
                        events(ConnectionEvent.Kind.FAIL_BACK, profiles[candidates.first()].name, null)
                        // Try the current server again, then every remaining backup before giving up.
                        candidates
                    }
                }
                WatchResult.Switch(next)
            }
            try {
                select<WatchResult> {
                    health.onAwait { it }
                    switch.onAwait { it }
                }
            } finally {
                health.cancel()
                switch.cancel()
            }
        }
    }

    /** The members, fastest server first; those that can't be timed keep their place after them. */
    private suspend fun ranked(profiles: List<Profile>, groupId: String?): List<Int> {
        if (!link.networkAvailable()) return profiles.indices.toList()
        report(TunnelState.Connecting(profiles.first().id, attempt, groupId, null))
        val times = link.latencies(profiles)
        events(ConnectionEvent.Kind.RESPONSE_TIMES, null, describe(profiles, times))
        return order(times)
    }

    /** While connected to [current]: a new order when another member answers clearly faster, else null. */
    private suspend fun fasterOrder(profiles: List<Profile>, current: Int): List<Int>? {
        if (!link.networkAvailable()) return null
        val times = link.latencies(profiles)
        val mine = times[current] ?: return null // nothing to compare with
        val best = order(times).first()
        val theirs = times[best] ?: return null
        if (best == current || !clearlyFaster(theirs, mine)) return null
        events(ConnectionEvent.Kind.FASTER, profiles[best].name, "${theirs.inWholeMilliseconds} ms, against ${mine.inWholeMilliseconds} ms for ${profiles[current].name}")
        return order(times)
    }

    private fun describe(profiles: List<Profile>, times: List<Duration?>) =
        profiles.indices.joinToString { "${profiles[it].name} ${times[it]?.let { t -> "${t.inWholeMilliseconds} ms" } ?: "no answer"}" }

    /** The index that connected, or null when every profile in [order] failed. */
    private suspend fun round(
        profiles: List<Profile>,
        order: List<Int>,
        groupId: String?,
        policy: FailoverPolicy,
        check: HealthCheck,
        lost: Profile?,
    ): Int? {
        val timeout = policy.connectTimeoutSec.coerceAtLeast(1).seconds
        for (index in order) {
            val profile = profiles[index]
            var tries = 0
            while (tries < policy.retriesPerProfile.coerceAtLeast(1)) {
                if (!link.networkAvailable()) {
                    report(TunnelState.Connecting(profile.id, attempt, groupId, WAITING_FOR_NETWORK, reconnecting = lost != null))
                    events(ConnectionEvent.Kind.WAITING_FOR_NETWORK, null, null)
                    link.awaitNetwork()
                }
                attempt++
                report(
                    if (lost != null && lost.id != profile.id) {
                        TunnelState.FailingOver(lost.id, profile.id, lastError.orEmpty(), groupId)
                    } else {
                        TunnelState.Connecting(profile.id, attempt, groupId, lastError, reconnecting = lost != null)
                    },
                )
                val result = connectWithin(timeout, profile, check)
                    ?: Result.failure(IllegalStateException("No working connection within ${timeout.inWholeSeconds} s"))
                if (result.isSuccess) return index
                val message = result.exceptionOrNull()?.message ?: "failed"
                lastError = "${profile.name}: $message"
                events(ConnectionEvent.Kind.ATTEMPT_FAILED, profile.name, message)
                // An attempt lost to a network change does not count against the profile.
                if (link.networkAvailable()) tries++
            }
        }
        return null
    }

    /** withTimeoutOrNull, except that time spent waiting for the user is not counted. */
    private suspend fun connectWithin(timeout: Duration, profile: Profile, check: HealthCheck): Result<Unit>? = coroutineScope {
        val attempt = async { link.connect(profile, check) }
        var left = timeout
        while (true) {
            val step = minOf(left, TICK)
            withTimeoutOrNull(step) { attempt.await() }?.let { return@coroutineScope it }
            if (!link.waitingForUser()) left -= step
            if (left <= Duration.ZERO) {
                attempt.cancelAndJoin()
                return@coroutineScope null
            }
        }
        @Suppress("UNREACHABLE_CODE")
        null
    }

    /** Timed members first, fastest first; ties and the untimed keep the list order. */
    private fun order(times: List<Duration?>): List<Int> = times.indices.sortedWith(compareBy({ times[it] == null }, { times[it] }))

    /** Worth a reconnect: at least 30 % and 20 ms faster, so noise doesn't make it hop. */
    private fun clearlyFaster(theirs: Duration, mine: Duration) = theirs <= mine * 0.7 && mine - theirs >= 20.milliseconds

    private fun backoff(failedRounds: Int): Duration =
        (5L shl (failedRounds - 1).coerceAtMost(5)).coerceAtMost(MAX_BACKOFF_SEC).seconds

    companion object {
        const val WAITING_FOR_NETWORK = "Waiting for a network"
        private const val MAX_BACKOFF_SEC = 120L
        private val TICK = 1.seconds
    }
}
