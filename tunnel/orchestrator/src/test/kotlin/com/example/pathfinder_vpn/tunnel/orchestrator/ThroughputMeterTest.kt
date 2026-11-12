package com.example.pathfinder_vpn.tunnel.orchestrator

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ThroughputMeterTest {
    @Test
    fun `rates per second and totals since the first sample`() {
        val meter = ThroughputMeter(capacity = 5)
        assertEquals(Throughput(emptyList(), 0, 0), meter.sample(0, 1_000, 500))
        val t = meter.sample(1_000, 3_000, 600)
        assertEquals(listOf(ThroughputSample(2_000, 100)), t.samples)
        assertEquals(2_000, t.rxBytes)
        assertEquals(100, t.txBytes)
    }

    @Test
    fun `a gap is filled with its average and the history is capped`() {
        val meter = ThroughputMeter(capacity = 5)
        meter.sample(0, 0, 0)
        val t = meter.sample(3_000, 3_000, 0)
        assertEquals(List(3) { ThroughputSample(1_000, 0) }, t.samples)
        val capped = meter.sample(13_000, 3_000, 0)
        assertEquals(List(5) { ThroughputSample(0, 0) }, capped.samples)
    }

    @Test
    fun `counters going backwards count as no traffic`() {
        val meter = ThroughputMeter()
        meter.sample(0, 5_000, 5_000)
        val t = meter.sample(1_000, 100, 100)
        assertEquals(listOf(ThroughputSample(0, 0)), t.samples)
        assertEquals(0, t.rxBytes)
    }
}
