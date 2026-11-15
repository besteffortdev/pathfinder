package com.example.pathfinder_vpn.feature.settings

import com.example.pathfinder_vpn.core.designsystem.appString
import androidx.compose.ui.res.stringResource
import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.core.content.ContextCompat
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.pathfinder_vpn.core.model.ManagedPolicy
import com.example.pathfinder_vpn.core.model.NetworkRules
import com.example.pathfinder_vpn.tunnel.orchestrator.currentWifiSsid
import com.example.pathfinder_vpn.tunnel.orchestrator.nearbyWifiSsids
import com.example.pathfinder_vpn.tunnel.orchestrator.requestWifiScan
import com.example.pathfinder_vpn.tunnel.orchestrator.wifiNameAccess
import kotlinx.coroutines.launch

/**
 * Settings → Automatic connection (tunnel/service NetworkRulesWatcher acts on it). [rules] is
 * what applies, [user] what the user stored; each managed key locks its own control.
 */
@Composable
internal fun NetworkRulesSection(rules: NetworkRules, user: NetworkRules, policy: ManagedPolicy, onChange: (NetworkRules) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var access by remember { mutableStateOf(context.wifiNameAccess()) }
    LifecycleResumeEffect(Unit) {
        access = context.wifiNameAccess()
        onPauseOrDispose { }
    }
    var message by remember { mutableStateOf<String?>(null) }
    val askPrecise = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { access = context.wifiNameAccess() }
    // On Android 11+ this opens the app's location page, where "Allow all the time" is.
    val askBackground = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { access = context.wifiNameAccess() }
    val listLocked = policy.trustedWifiSsids != null

    Text(stringResource(R.string.settings_connects_to_the_default_profile_or), style = MaterialTheme.typography.bodySmall)
    if (policy.autoConnectUntrustedWifi != null || policy.autoConnectMobileData != null || policy.disconnectOnTrustedWifi != null || listLocked) {
        Text(stringResource(R.string.settings_partly_set_by_your_organization), style = MaterialTheme.typography.bodySmall)
    }
    SwitchRow(stringResource(R.string.settings_connect_on_wi_fi_networks_you), rules.untrustedWifi, enabled = policy.autoConnectUntrustedWifi == null) {
        onChange(user.copy(untrustedWifi = it))
    }
    SwitchRow(stringResource(R.string.settings_connect_on_mobile_data), rules.mobileData, enabled = policy.autoConnectMobileData == null) {
        onChange(user.copy(mobileData = it))
    }
    SwitchRow(stringResource(R.string.settings_disconnect_on_trusted_wi_fi), rules.disconnectOnTrusted, enabled = policy.disconnectOnTrustedWifi == null) {
        onChange(user.copy(disconnectOnTrusted = it))
    }

    Text(stringResource(R.string.settings_trusted_wi_fi_networks), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
    if (rules.trustedSsids.isEmpty()) Text(stringResource(R.string.settings_none_every_wi_fi_network_counts), style = MaterialTheme.typography.bodySmall)
    rules.trustedSsids.forEach { ssid ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(ssid, Modifier.weight(1f))
            if (!listLocked) TextButton(onClick = { onChange(user.copy(trustedSsids = user.trustedSsids - ssid)) }) { Text(stringResource(R.string.settings_remove)) }
        }
    }
    if (!listLocked) {
        var name by remember { mutableStateOf("") }
        val add = {
            val trimmed = name.trim()
            if (trimmed.isNotEmpty() && trimmed !in user.trustedSsids) onChange(user.copy(trustedSsids = user.trustedSsids + trimmed))
            name = ""
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = name,
                onValueChange = { if (it.toByteArray().size <= MAX_SSID_BYTES) name = it },
                label = { Text(stringResource(R.string.settings_network_name)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { add() }),
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = add, enabled = name.isNotBlank()) { Text(stringResource(R.string.settings_add)) }
        }
        OutlinedButton(
            onClick = {
                if (!access.precise) {
                    askPrecise.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                } else {
                    scope.launch {
                        val ssid = context.currentWifiSsid()
                        message = when {
                            ssid == null -> appString(R.string.settings_no_wi_fi_name_connect_to)
                            ssid in user.trustedSsids -> appString(R.string.settings_is_already_trusted, ssid)
                            else -> null.also { onChange(user.copy(trustedSsids = user.trustedSsids + ssid)) }
                        }
                    }
                }
            },
        ) { Text(stringResource(R.string.settings_trust_the_current_wi_fi)) }
        var choosing by remember { mutableStateOf(false) }
        OutlinedButton(
            onClick = {
                if (!access.precise) {
                    askPrecise.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                } else {
                    choosing = true
                }
            },
        ) { Text(stringResource(R.string.settings_choose_from_nearby_networks)) }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (choosing) {
            NearbyWifiDialog(
                trusted = rules.trustedSsids,
                onTrust = { names -> onChange(user.copy(trustedSsids = (user.trustedSsids + names).distinct())) },
                onDismiss = { choosing = false },
            )
        }
    }

    if (rules.needsWifiNames && !access.complete) {
        Text(
            stringResource(R.string.settings_android_shows_wi_fi_names_only),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 8.dp),
        )
        when {
            !access.precise -> TextButton(onClick = {
                askPrecise.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            }) { Text(stringResource(R.string.settings_allow_precise_location)) }
            !access.allTheTime -> TextButton(onClick = { askBackground.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) }) {
                Text(stringResource(R.string.settings_allow_all_the_time))
            }
            !access.locationOn -> TextButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            }) { Text(stringResource(R.string.settings_turn_on_location)) }
        }
    }
    Text(
        stringResource(R.string.settings_acts_when_you_join_a_network),
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(top = 4.dp),
    )
}

/**
 * Wi-Fi networks in range, to tick and trust. Android 10+ hides the device's saved networks from
 * apps, so a scan is the closest list; a network out of range can still be typed by name.
 */
@Composable
private fun NearbyWifiDialog(trusted: List<String>, onTrust: (List<String>) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var networks by remember { mutableStateOf(context.nearbyWifiSsids()) }
    var scanning by remember { mutableStateOf(false) }
    val chosen = remember { mutableStateListOf<String>() }
    // Android gives apps no scan results while location is off; back from its settings, look again.
    var locationOn by remember { mutableStateOf(context.wifiNameAccess().locationOn) }
    LifecycleResumeEffect(Unit) {
        val wasOn = locationOn
        locationOn = context.wifiNameAccess().locationOn
        if (locationOn && !wasOn) {
            networks = context.nearbyWifiSsids()
            scanning = context.requestWifiScan()
        }
        onPauseOrDispose { }
    }
    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                networks = context.nearbyWifiSsids()
                scanning = false
            }
        }
        // A protected system broadcast: delivered to a receiver that isn't exported.
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        scanning = context.requestWifiScan()
        onDispose { context.unregisterReceiver(receiver) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_nearby_wi_fi_networks)) },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                if (!locationOn) {
                    Text(stringResource(R.string.settings_turn_on_location_to_see_the), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }) {
                        Text(stringResource(R.string.settings_turn_on_location))
                    }
                } else {
                    if (scanning) Text(stringResource(R.string.settings_scanning), style = MaterialTheme.typography.bodySmall)
                    if (networks.isEmpty() && !scanning) {
                        Text(stringResource(R.string.settings_no_networks_found_check_that_wi), style = MaterialTheme.typography.bodySmall)
                    }
                }
                networks.forEach { ssid ->
                    val already = ssid in trusted
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = already || ssid in chosen,
                                enabled = !already,
                                role = Role.Checkbox,
                                onValueChange = { on -> if (on) chosen += ssid else chosen -= ssid },
                            )
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Checkbox(checked = already || ssid in chosen, onCheckedChange = null, enabled = !already)
                        Text(if (already) stringResource(R.string.settings_trusted, ssid) else ssid)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onTrust(chosen.toList()); onDismiss() }, enabled = chosen.isNotEmpty()) {
                Text(if (chosen.size > 1) stringResource(R.string.settings_trust_2, chosen.size) else stringResource(R.string.settings_trust))
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { scanning = context.requestWifiScan() }, enabled = !scanning && locationOn) { Text(stringResource(R.string.settings_scan_again)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) }
            }
        },
    )
}

private const val MAX_SSID_BYTES = 32
