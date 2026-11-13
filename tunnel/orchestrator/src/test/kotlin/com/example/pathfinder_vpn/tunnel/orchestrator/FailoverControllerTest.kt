package com.example.pathfinder_vpn.tunnel.orchestrator

import com.example.pathfinder_vpn.core.model.ConnectionEvent
import com.example.pathfinder_vpn.core.model.FailoverPolicy
import com.example.pathfinder_vpn.core.model.HealthCheck
import com.example.pathfinder_vpn.core.model.NetworkOptions
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.ProfileSource
import com.example.pathfinder_vpn.core.model.Protocol
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.RuntimeFailureAction
import com.example.pathfinder_vpn.core.model.SecretRef
import com.example.pathfinder_vpn.core.model.TunnelState
import java.time.Instant
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FailoverControllerTest {
    private fun profile(id: String) = Profile(
        id, id.uppercase(), Protocol.WIREGUARD, ProfileSource.USER, locked = false, NetworkOptions(),
        ProtocolSettings.WireGuard(SecretRef("k"), listOf("10.0.0.2/32"), peers = emptyList()), Instant.EPOCH,
    )

    private val a = profile("a")
    private val b = profile("b")

    /** Each profile answers from its script, then fails; a null entry hangs until cancelled. */
    private class FakeLink : Link {
        val network = MutableStateFlow(true)
        val scripts = mutableMapOf<String, ArrayDeque<Result<Unit>?>>()
        val lostAfterMs = mutableMapOf<String, Long>()
        val attempts = mutableListOf<String>()

        fun script(id: String, results: List<Result<Unit>?>) {
            scripts[id] = ArrayDeque(results)
        }

        override fun networkAvailable() = network.value
        override suspend fun awaitNetwork() {
            network.first { it }
        }

        override suspend fun connect(profile: Profile, check: HealthCheck): Result<Unit> {
            attempts += profile.id
            val queue = scripts[profile.id]
            if (queue.isNullOrEmpty()) return Result.failure(IllegalStateException("refused"))
            return queue.removeFirst() ?: awaitCancellation()
        }

        override suspend fun monitor(profile: Profile, check: HealthCheck): String {
            delay(lostAfterMs[profile.id] ?: awaitCancellation())
            return "lost ${profile.id}"
        }
    }

    private val ok = Result.success(Unit)
    private val link = FakeLink()
    private val states = mutableListOf<TunnelState>()
    private val controller = FailoverController(link, { states += it }, { Instant.EPOCH })

    private fun TestScope.runInBackground(policy: FailoverPolicy, vararg profiles: Profile, keepTrying: Boolean = false) {
        backgroundScope.launch { controller.run(profiles.toList(), "g", policy, HealthCheck.Handshake, keepTrying) }
        runCurrent()
    }

    @Test
    fun `tries the profiles in order, each as often as the policy says`() = runTest {
        link.script("a", listOf(Result.failure(IllegalStateException("down")), Result.failure(IllegalStateException("down"))))
        link.script("b", listOf(ok))
        runInBackground(FailoverPolicy(retriesPerProfile = 2), a, b)

        assertEquals(listOf("a", "a", "b"), link.attempts)
        assertEquals(TunnelState.Connected("b", Instant.EPOCH, "g"), states.last())
        assertEquals(TunnelState.Connecting("a", 2, "g", "A: down"), states[1])
    }

    @Test
    fun `without loop, a failed round ends the session with the last error`() = runTest {
        val reason = controller.run(listOf(a, b), "g", FailoverPolicy(loop = false), HealthCheck.Handshake)
        assertEquals("B: refused", reason)
        assertEquals(listOf("a", "b"), link.attempts)
    }

    @Test
    fun `with loop, a failed round is retried after a growing backoff`() = runTest {
        link.script("b", listOf(Result.failure(IllegalStateException("x")), Result.failure(IllegalStateException("x")), ok))
        runInBackground(FailoverPolicy(), a, b)
        assertEquals(listOf("a", "b"), link.attempts)

        advanceTimeBy(5_001)
        assertEquals(listOf("a", "b", "a", "b"), link.attempts)
        advanceTimeBy(9_000)
        assertEquals(4, link.attempts.size)
        advanceTimeBy(1_001)
        assertEquals(listOf("a", "b", "a", "b", "a", "b"), link.attempts)
        assertEquals("b", (states.last() as TunnelState.Connected).profileId)
    }

    @Test
    fun `an attempt that does not finish in time moves on`() = runTest {
        link.script("a", listOf(null))
        link.script("b", listOf(ok))
        runInBackground(FailoverPolicy(connectTimeoutSec = 15), a, b)
        assertEquals(listOf("a"), link.attempts)

        advanceTimeBy(15_001)
        assertEquals(listOf("a", "b"), link.attempts)
        assertEquals(TunnelState.Connecting("b", 2, "g", "A: No working connection within 15 s"), states[1])
    }

    @Test
    fun `a lost tunnel fails over to the next profile`() = runTest {
        link.script("a", listOf(ok))
        link.script("b", listOf(ok))
        link.lostAfterMs["a"] = 60_000
        runInBackground(FailoverPolicy(), a, b)
        advanceTimeBy(60_001)

        assertEquals(listOf("a", "b"), link.attempts)
        assertEquals(TunnelState.FailingOver("a", "b", "lost a"), states[states.size - 2])
        assertEquals("b", (states.last() as TunnelState.Connected).profileId)
    }

    @Test
    fun `retry-same reconnects the lost profile, stop ends the session`() = runTest {
        link.script("a", listOf(ok, ok))
        link.lostAfterMs["a"] = 1_000
        runInBackground(FailoverPolicy(onRuntimeFailure = RuntimeFailureAction.RETRY_SAME), a, b)
        advanceTimeBy(1_001)
        assertEquals(listOf("a", "a"), link.attempts)

        val stopping = FakeLink().apply { script("a", listOf(ok)); lostAfterMs["a"] = 1_000 }
        val reason = FailoverController(stopping, {}).run(listOf(a, b), null, FailoverPolicy(onRuntimeFailure = RuntimeFailureAction.STOP), HealthCheck.Handshake)
        assertEquals("lost a", reason)
        assertEquals(listOf("a"), stopping.attempts)
    }

    @Test
    fun `fail-back returns to a higher-priority profile once it works again`() = runTest {
        link.script("a", listOf(Result.failure(IllegalStateException("down")), ok))
        link.script("b", listOf(ok))
        runInBackground(FailoverPolicy(failBack = true, failBackIntervalSec = 300), a, b)
        assertEquals(listOf("a", "b"), link.attempts)

        advanceTimeBy(300_001)
        assertEquals(listOf("a", "b", "a"), link.attempts)
        assertEquals("a", (states.last() as TunnelState.Connected).profileId)
    }

    @Test
    fun `no network means waiting, not failing over`() = runTest {
        link.network.value = false
        link.script("a", listOf(ok))
        runInBackground(FailoverPolicy(), a, b)
        assertEquals(emptyList<String>(), link.attempts)
        assertEquals(FailoverController.WAITING_FOR_NETWORK, (states.last() as TunnelState.Connecting).lastError)

        link.network.value = true
        runCurrent()
        assertEquals(listOf("a"), link.attempts)
    }

    @Test
    fun `a single profile keeps trying once it has connected`() = runTest {
        link.script("a", listOf(ok))
        link.lostAfterMs["a"] = 1_000
        runInBackground(FailoverPolicy(loop = false), a, keepTrying = true)
        advanceTimeBy(1_001)
        assertEquals(listOf("a", "a"), link.attempts)

        advanceTimeBy(5_001)
        assertEquals(listOf("a", "a", "a"), link.attempts)
    }

    @Test
    fun `records failed attempts, the connection and its loss for the history`() = runTest {
        val events = mutableListOf<String>()
        val recording = FailoverController(link, { states += it }, { Instant.EPOCH }) { kind, profile, detail ->
            events += listOfNotNull(kind.name, profile, detail).joinToString(" ")
        }
        link.script("a", listOf(Result.failure(IllegalStateException("down"))))
        link.script("b", listOf(ok))
        link.lostAfterMs["b"] = 1_000
        val reason = recording.run(listOf(a, b), "g", FailoverPolicy(loop = false, onRuntimeFailure = RuntimeFailureAction.STOP), HealthCheck.Handshake)

        assertEquals("lost b", reason)
        assertEquals(
            listOf("${ConnectionEvent.Kind.ATTEMPT_FAILED} A down", "CONNECTED B", "LOST B lost b"),
            events,
        )
    }

    @Test
    fun `time spent waiting for the user does not count against the attempt`() = runTest {
        var waiting = true
        val signingIn = object : Link by link {
            override fun waitingForUser() = waiting
        }
        link.script("a", listOf(null)) // hangs until cancelled
        val reasons = mutableListOf<String>()
        backgroundScope.launch {
            reasons += FailoverController(signingIn, { states += it }, { Instant.EPOCH })
                .run(listOf(a), "g", FailoverPolicy(connectTimeoutSec = 10, retriesPerProfile = 1, loop = false), HealthCheck.Handshake)
        }
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(listOf("a"), link.attempts)
        assertEquals(emptyList<String>(), reasons)

        waiting = false
        advanceTimeBy(11_000)
        runCurrent()
        assertEquals(listOf("No working connection within 10 s"), reasons.map { it.substringAfter(": ") })
    }
}
