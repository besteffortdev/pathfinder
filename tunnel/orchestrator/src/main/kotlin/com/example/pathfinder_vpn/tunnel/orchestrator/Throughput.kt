package com.example.pathfinder_vpn.tunnel.orchestrator

import android.net.TrafficStats
import android.os.Process
import android.os.SystemClock
import com.example.pathfinder_vpn.core.model.TunnelState
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf

/** Bytes per second in one sampling interval. */
data class ThroughputSample(val rxPerSec: Long, val txPerSec: Long)

/** The last [ThroughputMeter.capacity] seconds, oldest first, and the totals since the tunnel came up. */
data class Throughput(val samples: List<ThroughputSample>, val rxBytes: Long, val txBytes: Long)

/**
 * Turns cumulative byte counters into per-second rates. A gap between samples (nobody was
 * watching) is filled with its average rate, so the graph and the totals stay continuous.
 */
class ThroughputMeter(val capacity: Int = 60) {
    private val samples = ArrayDeque<ThroughputSample>()
    private var startRx = -1L
    private var startTx = -1L
    private var lastRx = 0L
    private var lastTx = 0L
    private var lastMs = 0L

    @Synchronized
    fun sample(nowMs: Long, rx: Long, tx: Long): Throughput {
        if (startRx < 0) {
            startRx = rx
            startTx = tx
        } else if (nowMs > lastMs) {
            val elapsedMs = nowMs - lastMs
            val rate = ThroughputSample(
                rxPerSec = (rx - lastRx).coerceAtLeast(0) * 1000 / elapsedMs,
                txPerSec = (tx - lastTx).coerceAtLeast(0) * 1000 / elapsedMs,
            )
            val seconds = (elapsedMs / 1000.0).roundToLong().coerceIn(1, capacity.toLong())
            repeat(seconds.toInt()) { samples.addLast(rate) }
            while (samples.size > capacity) samples.removeFirst()
        } else {
            return current(rx, tx)
        }
        lastRx = rx
        lastTx = tx
        lastMs = nowMs
        return current(rx, tx)
    }

    private fun current(rx: Long, tx: Long) =
        Throughput(samples.toList(), (rx - startRx).coerceAtLeast(0), (tx - startTx).coerceAtLeast(0))
}

/**
 * Throughput of the current connection, from this app's own traffic counters: the engines' sockets
 * belong to this app, so they count the tunnel's encrypted traffic (including protocol overhead),
 * while the apps using the tunnel are counted under their own uids.
 */
@Singleton
class ThroughputMonitor @Inject constructor(private val connectionManager: ConnectionManager) {
    private class Session(val since: Instant, val meter: ThroughputMeter)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val session = MutableStateFlow<Session?>(null)
    private var started = false

    /** Called once at app start, so the baseline is taken when the tunnel comes up even with no screen open. */
    fun start() {
        if (started) return
        started = true
        scope.launch { connectionManager.state.collect(::onState) }
    }

    private fun onState(state: TunnelState) {
        val since = (state as? TunnelState.Connected)?.since
        if (since == session.value?.since) return
        session.value = since?.let { at ->
            Session(at, ThroughputMeter().also { meter -> counters()?.let { (rx, tx) -> meter.sample(now(), rx, tx) } })
        }
    }

    /** Samples once a second while collected; null while not connected or without traffic counters. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val throughput: Flow<Throughput?> = session.flatMapLatest { current ->
        if (current == null) flowOf(null) else flow {
            while (true) {
                val (rx, tx) = counters() ?: return@flow emit(null)
                emit(current.meter.sample(now(), rx, tx))
                delay(1_000)
            }
        }
    }

    private fun now() = SystemClock.elapsedRealtime()

    private fun counters(): Pair<Long, Long>? {
        val uid = Process.myUid()
        val rx = TrafficStats.getUidRxBytes(uid)
        val tx = TrafficStats.getUidTxBytes(uid)
        return if (rx == TrafficStats.UNSUPPORTED.toLong() || tx == TrafficStats.UNSUPPORTED.toLong()) null else rx to tx
    }
}
