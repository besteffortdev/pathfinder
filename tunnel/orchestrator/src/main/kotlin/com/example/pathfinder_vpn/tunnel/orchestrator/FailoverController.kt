package com.example.pathfinder_vpn.tunnel.orchestrator

import com.example.pathfinder_vpn.core.model.ConnectionEvent
import com.example.pathfinder_vpn.core.model.FailoverPolicy
import com.example.pathfinder_vpn.core.model.HealthCheck
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.RuntimeFailureAction
import com.example.pathfinder_vpn.core.model.TunnelState
import java.time.Instant
import kotlin.time.Duration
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
        var order = all
        var lost: Profile? = null
        var failedRounds = 0
        var everConnected = false
        while (true) {
            val index = round(profiles, order, groupId, policy, check, lost)
            if (index == null) {
                failedRounds++
                if (!policy.loop && !(keepTryingOnceConnected && everConnected)) return lastError ?: "Could not connect"
                delay(backoff(failedRounds))
                order = all
                continue
            }
            val profile = profiles[index]
            everConnected = true
            failedRounds = 0
            attempt = 0
            lost = null
            report(TunnelState.Connected(profile.id, now(), groupId))
            events(ConnectionEvent.Kind.CONNECTED, profile.name, null)

            val failBack = policy.failBack && index > 0
            val reason = if (failBack) {
                withTimeoutOrNull(policy.failBackIntervalSec.seconds) { link.monitor(profile, check) }
            } else {
                link.monitor(profile, check)
            }
            if (reason == null) {
                // Fail-back: try the higher-priority profiles once, then this one again.
                events(ConnectionEvent.Kind.FAIL_BACK, profiles.first().name, null)
                order = (0..index).toList()
                continue
            }
            lastError = reason
            events(ConnectionEvent.Kind.LOST, profile.name, reason)
            lost = profile
            order = when (policy.onRuntimeFailure) {
                RuntimeFailureAction.STOP -> return reason
                RuntimeFailureAction.RETRY_SAME -> all.map { (it + index) % all.size }
                RuntimeFailureAction.NEXT -> all.map { (it + index + 1) % all.size }
            }
        }
    }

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

    private fun backoff(failedRounds: Int): Duration =
        (5L shl (failedRounds - 1).coerceAtMost(5)).coerceAtMost(MAX_BACKOFF_SEC).seconds

    companion object {
        const val WAITING_FOR_NETWORK = "Waiting for a network"
        private const val MAX_BACKOFF_SEC = 120L
        private val TICK = 1.seconds
    }
}
