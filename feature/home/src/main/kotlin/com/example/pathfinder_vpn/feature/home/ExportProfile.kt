package com.example.pathfinder_vpn.feature.home

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
        title = { Text("Export ${profile.name}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "The file holds the profile's keys in clear text. Keep it to yourself, or send it over a channel you trust.",
                    style = MaterialTheme.typography.bodySmall,
                )
                formats.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth()
                            .selectable(selected = format == option, role = Role.RadioButton, onClick = { format = option })
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = format == option, onClick = null)
                        Text(option.label)
                    }
                }
                if (ProfileFormats.hasOptionalCredentials(profile, format)) {
                    Row(
                        Modifier.fillMaxWidth()
                            .toggleable(value = credentials, role = Role.Checkbox, onValueChange = { credentials = it })
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Checkbox(checked = credentials, onCheckedChange = null)
                        Text("Include the user name and password")
                    }
                }
                if (format == ProfileFormat.VPNCONF) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Password (optional)") },
                        supportingText = { Text("At least $MIN_PASSWORD characters. Pathfinder asks for it when importing.") },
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
            ) { Text(if (format == ProfileFormat.WIREGUARD_QR) "Show" else "Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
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
                    Image(bitmap.asImageBitmap(), contentDescription = "QR code of $name", Modifier.background(Color.White).size(260.dp))
                } else {
                    Text("This configuration is too large for a QR code. Save it as a file instead.")
                }
                Text("Scan it in the WireGuard app: + → Scan from QR code. It contains the private key.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

private const val MIN_PASSWORD = 8
private const val QR_PIXELS = 720
