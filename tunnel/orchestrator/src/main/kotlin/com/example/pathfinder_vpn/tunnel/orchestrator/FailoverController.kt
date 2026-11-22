package com.example.pathfinder_vpn.tunnel.orchestrator

import com.example.pathfinder_vpn.core.model.ConnectionEvent
import com.example.pathfinder_vpn.core.model.FailoverPolicy
import com.example.pathfinder_vpn.core.model.HealthCheck
import com.example.pathfinder_vpn.core.model.MemberOrder
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.RuntimeFailureAction
import com.example.pathfinder_vpn.core.model.TunnelState
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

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

/**
 * Design section 6.2: tries the profiles in order, each [FailoverPolicy.retriesPerProfile] times
 * within [FailoverPolicy.connectTimeoutSec]; backs off when a round fails ([FailoverPolicy.loop]);
 * reacts to a lost tunnel per [FailoverPolicy.onRuntimeFailure]; optionally fails back to a
 * higher-priority profile. A single profile is a group of one.
 *
 * [run] returns only on a final failure, with the reason. Cancel it to disconnect.
 */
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
                order = firstOrder()
                continue
            }
            val profile = profiles[index]
            everConnected = true
            failedRounds = 0
            attempt = 0
            lost = null
            report(TunnelState.Connected(profile.id, now(), groupId))
            events(ConnectionEvent.Kind.CONNECTED, profile.name, null)

            // Fail-back: try the higher-priority profiles, or (fastest first) a clearly faster one.
            val looks = policy.failBack && (if (fastest) true else index > 0)
            var next: List<Int>? = null
            var reason: String? = null
            while (next == null && reason == null) {
                reason = if (looks) {
                    withTimeoutOrNull(policy.failBackIntervalSec.seconds) { link.monitor(profile, check) }
                } else {
                    link.monitor(profile, check)
                }
                if (reason != null) break
                if (!fastest) {
                    events(ConnectionEvent.Kind.FAIL_BACK, profiles.first().name, null)
                    next = (0..index).toList()
                } else {
                    next = fasterOrder(profiles, index)
                }
            }
            if (next != null) {
                order = next
                continue
            }
            val why = checkNotNull(reason)
            lastError = why
            events(ConnectionEvent.Kind.LOST, profile.name, why)
            lost = profile
            order = when (policy.onRuntimeFailure) {
                RuntimeFailureAction.STOP -> return why
                RuntimeFailureAction.RETRY_SAME -> all.map { (it + index) % all.size }
                RuntimeFailureAction.NEXT -> all.map { (it + index + 1) % all.size }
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
                    report(TunnelState.Connecting(profile.id, attempt, groupId, WAITING_FOR_NETWORK))
                    events(ConnectionEvent.Kind.WAITING_FOR_NETWORK, null, null)
                    link.awaitNetwork()
                }
                attempt++
                report(
                    if (lost != null && lost.id != profile.id) {
                        TunnelState.FailingOver(lost.id, profile.id, lastError.orEmpty())
                    } else {
                        TunnelState.Connecting(profile.id, attempt, groupId, lastError)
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
