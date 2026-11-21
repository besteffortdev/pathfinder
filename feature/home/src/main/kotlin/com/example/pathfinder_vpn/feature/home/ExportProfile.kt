package com.example.pathfinder_vpn.feature.home

import androidx.compose.ui.res.stringResource
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.pathfinder_vpn.config.format.ProfileFormat
import com.example.pathfinder_vpn.config.format.ProfileFormats
import com.example.pathfinder_vpn.core.designsystem.SecureDialogProperties
import com.example.pathfinder_vpn.core.model.Profile
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.journeyapps.barcodescanner.BarcodeEncoder

/** Format, sign-in details and an optional password for one profile's export. */
@Composable
internal fun ExportProfileDialog(
    profile: Profile,
    onExport: (format: ProfileFormat, credentials: Boolean, password: CharArray?) -> Unit,
    onDismiss: () -> Unit,
) {
    val formats = remember(profile) { ProfileFormats.available(profile) }
    var format by remember { mutableStateOf(formats.first()) }
    var credentials by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    val passwordOk = format != ProfileFormat.VPNCONF || password.isEmpty() || password.length >= MIN_PASSWORD
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = SecureDialogProperties,
        title = { Text(stringResource(R.string.home_export, profile.name)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.home_the_file_holds_the_profile_s),
                    style = MaterialTheme.typography.bodySmall,
                )
                formats.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp).selectable(selected = format == option, role = Role.RadioButton, onClick = { format = option })
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = format == option, onClick = null)
                        Text(option.label)
                    }
                }
                if (profile.network.transport != null && format != ProfileFormat.VPNCONF) {
                    Text(
                        stringResource(R.string.home_relay_not_in_format),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (ProfileFormats.hasOptionalCredentials(profile, format)) {
                    Row(
                        Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp).toggleable(value = credentials, role = Role.Checkbox, onValueChange = { credentials = it })
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Checkbox(checked = credentials, onCheckedChange = null)
                        Text(stringResource(R.string.home_include_the_user_name_and_password))
                    }
                }
                if (format == ProfileFormat.VPNCONF) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text(stringResource(R.string.home_password_optional)) },
                        supportingText = { Text(stringResource(R.string.home_at_least_characters_pathfinder_asks_for, MIN_PASSWORD)) },
                        isError = !passwordOk,
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onExport(format, credentials, password.takeIf { format == ProfileFormat.VPNCONF && it.isNotEmpty() }?.toCharArray())
                    onDismiss()
                },
                enabled = passwordOk,
            ) { Text(if (format == ProfileFormat.WIREGUARD_QR) stringResource(R.string.home_show) else stringResource(R.string.home_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.home_cancel)) } },
    )
}

/** A WireGuard configuration as a QR code, for the WireGuard app's "Scan from QR code". */
@Composable
internal fun QrCodeDialog(name: String, text: String, onDismiss: () -> Unit) {
    val bitmap: Bitmap? = remember(text) {
        runCatching {
            BarcodeEncoder().encodeBitmap(text, BarcodeFormat.QR_CODE, QR_PIXELS, QR_PIXELS, mapOf(EncodeHintType.MARGIN to 1))
        }.getOrNull()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = SecureDialogProperties, // the code is the private key
        title = { Text(name) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (bitmap != null) {
                    // Dark modules on white, whatever the theme: scanners expect it.
                    Image(bitmap.asImageBitmap(), contentDescription = stringResource(R.string.home_qr_code_of, name), Modifier.background(Color.White).size(260.dp))
                } else {
                    Text(stringResource(R.string.home_this_configuration_is_too_large_for))
                }
                Text(stringResource(R.string.home_scan_it_in_the_wireguard_app), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.home_done)) } },
    )
}

private const val MIN_PASSWORD = 8
private const val QR_PIXELS = 720
