package com.example.pathfinder_vpn.feature.home

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.label

/** The device ID the network's admin authorizes (ZeroTier Central: Members), with Copy. */
@Composable
internal fun DeviceIdDialog(profile: Profile, load: suspend (Profile) -> Result<String>, onDismiss: () -> Unit) {
    val id by produceState<Result<String>?>(null, profile.id) { value = load(profile) }
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.home_device_id)) },
        text = {
            Column {
                when (val r = id) {
                    null -> CircularProgressIndicator()
                    else -> r.fold(
                        onSuccess = {
                            SelectionContainer {
                                Text(it, style = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily.Monospace))
                            }
                            Spacer(Modifier.height(12.dp))
                            Text(stringResource(R.string.home_device_id_hint, profile.protocol.label()))
                        },
                        onFailure = { Text(stringResource(R.string.home_device_id_failed, it.message.orEmpty())) },
                    )
                }
            }
        },
        confirmButton = {
            val value = id?.getOrNull()
            if (value != null) {
                TextButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Device ID", value))
                    onDismiss()
                }) { Text(stringResource(R.string.home_copy)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.home_close)) } },
    )
}
