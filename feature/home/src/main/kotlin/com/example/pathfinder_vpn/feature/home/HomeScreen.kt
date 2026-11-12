package com.example.pathfinder_vpn.feature.home

import android.Manifest
import android.app.Activity
import android.net.VpnService
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.pathfinder_vpn.core.model.ManagedPolicy
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.ProfileSource
import com.example.pathfinder_vpn.core.model.TunnelState
import com.example.pathfinder_vpn.core.model.label

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpenSettings: () -> Unit,
    onAddProfile: () -> Unit,
    onOpenImport: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var pendingDelete by remember { mutableStateOf<Profile?>(null) }

    // One-time VPN consent (skipped when the MDM sets the app as always-on VPN).
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) viewModel.connect()
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Pathfinder VPN") },
                actions = {
                    TextButton(onClick = onOpenImport) { Text("Import") }
                    TextButton(onClick = onOpenSettings) { Text("Settings") }
                },
            )
        },
        floatingActionButton = {
            if (state.policy.allowUserProfiles) ExtendedFloatingActionButton(onClick = onAddProfile) { Text("Add profile") }
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(state.tunnel.label(), style = MaterialTheme.typography.headlineMedium)
            Button(
                onClick = {
                    if (state.active) {
                        viewModel.disconnect()
                    } else {
                        VpnService.prepare(context)?.let(consent::launch) ?: viewModel.connect()
                    }
                },
                enabled = if (state.active) state.policy.allowUserDisconnect else state.selectedId != null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (state.active) "Disconnect" else "Connect")
            }

            if (state.active && !state.policy.allowUserDisconnect) {
                Text("Your organization does not allow disconnecting.", style = MaterialTheme.typography.bodySmall)
            }

            if (state.profiles.isEmpty()) {
                Text(
                    if (state.policy.allowUserProfiles) "No profiles yet. Tap \"Add profile\" to create one."
                    else "No profiles yet. Your organization provides them.",
                )
            } else {
                LazyColumn {
                    items(state.profiles, key = { it.id }) { profile ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = profile.id == state.selectedId,
                                    enabled = !state.active && state.policy.allowProfileSwitch && state.policy.allows(profile.protocol),
                                    role = Role.RadioButton,
                                    onClick = { viewModel.select(profile.id) },
                                )
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(selected = profile.id == state.selectedId, onClick = null)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(profile.name)
                                Text(
                                    profile.subtitle(state.policy),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            if (!profile.locked) {
                                TextButton(onClick = { pendingDelete = profile }, enabled = !state.active) { Text("Delete") }
                            }
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { profile ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete ${profile.name}?") },
            text = { Text("The profile and its keys are removed from this device.") },
            confirmButton = {
                TextButton(onClick = { viewModel.delete(profile); pendingDelete = null }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } },
        )
    }
}

private fun Profile.subtitle(policy: ManagedPolicy): String = listOfNotNull(
    protocol.label(),
    when (source) {
        ProfileSource.MANAGED_CONFIG -> "managed"
        ProfileSource.FILE_IMPORT -> "provisioned"
        ProfileSource.USER -> null
    },
    "not allowed by your organization".takeUnless { policy.allows(protocol) },
).joinToString(" · ")

private fun TunnelState.label(): String = when (this) {
    TunnelState.Disconnected -> "Disconnected"
    is TunnelState.Connecting -> "Connecting…"
    is TunnelState.Connected -> "Connected"
    is TunnelState.FailingOver -> "Failing over…"
    is TunnelState.Blocking -> "Blocked by kill switch"
    is TunnelState.Error -> "Error: $reason"
}
