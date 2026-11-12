package com.example.pathfinder_vpn.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.example.pathfinder_vpn.core.designsystem.LocalVpnStatusColors
import com.example.pathfinder_vpn.core.model.HealthCheck
import com.example.pathfinder_vpn.core.model.RuntimeFailureAction
import com.example.pathfinder_vpn.core.model.TunnelState
import com.example.pathfinder_vpn.tunnel.orchestrator.HealthStatus
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay

/** Under the graph: the last check that passed and, while checks fail, how close a switch is. */
@Composable
internal fun HealthBox(health: HealthStatus, whenLost: String, modifier: Modifier = Modifier) {
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = Instant.now()
            delay(1_000)
        }
    }
    val colors = MaterialTheme.colorScheme
    val toNext = Duration.between(now, health.nextCheckAt).seconds.coerceAtLeast(0)
    Column(
        modifier = modifier
            .clip(MaterialTheme.shapes.small)
            .background(colors.surfaceVariant)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(health.check.title(), style = MaterialTheme.typography.titleSmall)
        Text(
            "Last passed ${ago(Duration.between(health.lastPassed, now))}",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        if (health.failures == 0) {
            Text(
                if (toNext == 0L) "Checking…" else "Next check in $toNext s",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        } else {
            val left = (health.failuresAllowed - health.failures).coerceAtLeast(1)
            // The next check, plus a full interval for each further failure it takes.
            val eta = toNext + (left - 1) * health.interval.seconds
            Text(
                "Failed ${health.failures} of ${health.failuresAllowed} in a row. " +
                    "$left more failed ${if (left == 1) "check" else "checks"} and it $whenLost, in about $eta s.",
                style = MaterialTheme.typography.bodySmall,
                color = LocalVpnStatusColors.current.error,
            )
        }
    }
}

private fun HealthCheck.title() = when (this) {
    HealthCheck.Handshake -> "Check: the server answers"
    is HealthCheck.HttpProbe -> "Check: $url answers $expectStatus"
    is HealthCheck.DnsProbe -> "Check: $hostname resolves through the VPN"
    is HealthCheck.Ping -> "Check: $host answers a ping through the VPN"
}

private fun ago(elapsed: Duration): String {
    val s = elapsed.seconds.coerceAtLeast(0)
    return when {
        s < 5 -> "just now"
        s < 120 -> "$s s ago"
        else -> "${s / 60} min ago"
    }
}

/** What a lost connection leads to, as FailoverController does it: "switches to Backup", "reconnects", "disconnects". */
internal fun HomeUiState.whenLost(): String {
    val connected = tunnel as? TunnelState.Connected ?: return "reconnects"
    val group = connected.groupId?.let { id -> groups.firstOrNull { it.id == id } } ?: return "reconnects"
    return when (group.policy.onRuntimeFailure) {
        RuntimeFailureAction.STOP -> "disconnects"
        RuntimeFailureAction.RETRY_SAME -> "reconnects"
        RuntimeFailureAction.NEXT -> {
            val usable = group.profileIds.filter { id -> profiles.any { it.id == id && it.enabled } }
            val next = usable.getOrNull((usable.indexOf(connected.profileId) + 1) % usable.size.coerceAtLeast(1))
            if (next == null || next == connected.profileId) "reconnects" else "switches to ${name(next)}"
        }
    }
}
