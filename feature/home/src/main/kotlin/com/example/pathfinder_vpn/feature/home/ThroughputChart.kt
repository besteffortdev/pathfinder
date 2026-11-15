package com.example.pathfinder_vpn.feature.home

import com.example.pathfinder_vpn.core.designsystem.appString
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.pathfinder_vpn.tunnel.orchestrator.Throughput
import com.patrykandpatrick.vico.compose.cartesian.CartesianChartHost
import com.patrykandpatrick.vico.compose.cartesian.axis.VerticalAxis
import com.patrykandpatrick.vico.compose.cartesian.data.CartesianChartModelProducer
import com.patrykandpatrick.vico.compose.cartesian.data.lineSeries
import com.patrykandpatrick.vico.compose.cartesian.layer.LineCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLine
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLineCartesianLayer
import com.patrykandpatrick.vico.compose.common.Fill
import com.patrykandpatrick.vico.compose.cartesian.rememberCartesianChart
import com.patrykandpatrick.vico.compose.common.ProvideVicoTheme
import com.patrykandpatrick.vico.compose.m3.common.rememberM3VicoTheme

/** Download and upload rates of the last minute, with the current rate and session totals. */
@Composable
internal fun ThroughputChart(throughput: Throughput, modifier: Modifier = Modifier) {
    val samples = throughput.samples
    // One unit for the whole window, so the axis reads naturally (kbit/s on an idle link).
    val peak = samples.maxOfOrNull { maxOf(it.rxPerSec, it.txPerSec) } ?: 0L
    val (unit, divisor) = if (peak * 8 >= 1_000_000) "Mbit/s" to 1_000_000.0 else "kbit/s" to 1_000.0
    val producer = remember { CartesianChartModelProducer() }
    LaunchedEffect(samples, divisor) {
        if (samples.isEmpty()) return@LaunchedEffect
        producer.runTransaction {
            lineSeries {
                series(samples.map { it.rxPerSec * 8 / divisor })
                series(samples.map { it.txPerSec * 8 / divisor })
            }
        }
    }
    val last = samples.lastOrNull()
    val colors = MaterialTheme.colorScheme
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Legend("↓ ${rate(last?.rxPerSec ?: 0)}", stringResource(R.string.home_received, bytes(throughput.rxBytes)), colors.primary)
            Legend("↑ ${rate(last?.txPerSec ?: 0)}", stringResource(R.string.home_sent, bytes(throughput.txBytes)), colors.tertiary)
        }
        if (samples.isNotEmpty()) {
            ProvideVicoTheme(rememberM3VicoTheme()) {
                CartesianChartHost(
                    chart = rememberCartesianChart(
                        rememberLineCartesianLayer(
                            LineCartesianLayer.LineProvider.series(
                                LineCartesianLayer.rememberLine(fill = LineCartesianLayer.LineFill.single(Fill(colors.primary))),
                                LineCartesianLayer.rememberLine(fill = LineCartesianLayer.LineFill.single(Fill(colors.tertiary))),
                            ),
                        ),
                        startAxis = VerticalAxis.rememberStart(),
                    ),
                    modelProducer = producer,
                    modifier = Modifier.fillMaxWidth().height(140.dp),
                    animateIn = false,
                )
            }
            Text(stringResource(R.string.home_last_minute_in_including_vpn_overhead, unit), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Legend(value: String, detail: String, color: Color) {
    Column {
        Text(value, style = MaterialTheme.typography.titleSmall, color = color)
        Text(detail, style = MaterialTheme.typography.bodySmall)
    }
}

private fun rate(bytesPerSec: Long): String {
    val bits = bytesPerSec * 8.0
    return when {
        bits >= 1_000_000 -> appString(R.string.home_1f_mbit_s).format(bits / 1_000_000)
        bits >= 1_000 -> appString(R.string.home_0f_kbit_s).format(bits / 1_000)
        else -> appString(R.string.home_0f_bit_s).format(bits)
    }
}

private fun bytes(count: Long): String = when {
    count >= 1L shl 30 -> "%.2f GB".format(count / (1L shl 30).toDouble())
    count >= 1L shl 20 -> "%.1f MB".format(count / (1L shl 20).toDouble())
    count >= 1L shl 10 -> "%.0f kB".format(count / (1L shl 10).toDouble())
    else -> "$count B"
}
