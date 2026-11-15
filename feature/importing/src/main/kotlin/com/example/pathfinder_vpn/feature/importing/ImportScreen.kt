package com.example.pathfinder_vpn.feature.importing

import com.example.pathfinder_vpn.core.designsystem.appString
import androidx.compose.ui.res.stringResource
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.designsystem.SecureDialogProperties
import com.example.pathfinder_vpn.core.designsystem.PathfinderTopBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.pathfinder_vpn.config.watcher.FolderAccess
import com.example.pathfinder_vpn.config.watcher.PendingFile
import com.example.pathfinder_vpn.core.model.ImportRecord
import com.example.pathfinder_vpn.core.model.ImportStatus
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Provisioning folder status, manual import and import history (design sections 8 and 10.1). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportScreen(onBack: () -> Unit, viewModel: ImportViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val pending by viewModel.pending.collectAsStateWithLifecycle()
    val signedOnly by viewModel.signedOnly.collectAsStateWithLifecycle()
    val passwordPrompt by viewModel.passwordPrompt.collectAsStateWithLifecycle()
    var askExport by remember { mutableStateOf(false) }
    val context = LocalContext.current
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose {}
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.usePickedFolder(uri)
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importFile(context.contentResolver, uri)
    }
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        viewModel.exportTo(context.contentResolver, uri)
    }

    passwordPrompt?.let { asked ->
        PasswordDialog(asked, busy = state.busy, onSubmit = viewModel::submitPassword, onDismiss = viewModel::cancelPassword)
    }
    if (askExport) {
        ExportDialog(
            onExport = { password ->
                askExport = false
                viewModel.setExportPassword(password)
                exportPicker.launch(viewModel.exportFileName())
            },
            onDismiss = { askExport = false },
        )
    }

    Scaffold(
        topBar = {
            PathfinderTopBar(
                title = { Text(stringResource(R.string.import_import)) },
                navigationIcon = { TextButton(onClick = onBack) { Text(stringResource(R.string.import_back)) } },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.import_provisioning_folder), style = MaterialTheme.typography.titleMedium)
            Text(state.folderPath, style = MaterialTheme.typography.bodySmall)
            when (state.access) {
                is FolderAccess.AllFiles -> Text(stringResource(R.string.import_watched_with_all_files_access))
                is FolderAccess.PickedFolder -> Text(stringResource(R.string.import_using_the_folder_you_picked_it))
                FolderAccess.None -> Text(stringResource(R.string.import_the_app_cannot_read_the_folder), color = MaterialTheme.colorScheme.error)
            }
            Text(
                if (signedOnly) {
                    stringResource(R.string.import_files_signed_by_your_organization_apply)
                } else {
                    stringResource(R.string.import_other_apps_can_put_files_in)
                },
                style = MaterialTheme.typography.bodySmall,
            )
            pending.forEach { file ->
                PendingItem(
                    file,
                    enabled = !state.busy,
                    onApply = { viewModel.approve(file) },
                    onUnlock = { viewModel.unlock(file) },
                    onRefuse = { viewModel.refuse(file) },
                )
            }
            if (state.access !is FolderAccess.AllFiles) {
                Button(onClick = { openAllFilesAccess(context) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.import_allow_all_files_access)) }
                OutlinedButton(onClick = { folderPicker.launch(null) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (state.access is FolderAccess.PickedFolder) stringResource(R.string.import_pick_another_folder) else stringResource(R.string.import_pick_the_folder_instead))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = viewModel::scanNow, enabled = state.access != FolderAccess.None && !state.busy) { Text(stringResource(R.string.import_scan_now)) }
                // Provisioning files have no registered MIME type, so the picker cannot be filtered.
                OutlinedButton(onClick = { filePicker.launch(arrayOf("*/*")) }, enabled = !state.busy) { Text(stringResource(R.string.import_import_a_file)) }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(state.deleteAfterImport, enabled = !state.deleteLocked, role = Role.Switch, onValueChange = viewModel::setDeleteAfterImport)
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.import_delete_files_after_import))
                    Text(
                        if (state.deleteLocked) stringResource(R.string.import_set_by_your_organization) else stringResource(R.string.import_recommended_the_files_contain_keys_when),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                PathfinderSwitch(checked = state.deleteAfterImport, onCheckedChange = null, enabled = !state.deleteLocked)
            }

            HorizontalDivider()
            Text(stringResource(R.string.import_export), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.import_saves_your_profiles_failover_groups_firewall),
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(onClick = { askExport = true }, enabled = !state.busy) { Text(stringResource(R.string.import_export_to_a_file)) }
            state.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }

            HorizontalDivider()
            Text(stringResource(R.string.import_history), style = MaterialTheme.typography.titleMedium)
            if (state.history.isEmpty()) Text(stringResource(R.string.import_no_imports_yet))
            state.history.forEach { HistoryItem(it) }
        }
    }
}

@Composable
private fun PendingItem(file: PendingFile, enabled: Boolean, onApply: () -> Unit, onUnlock: () -> Unit, onRefuse: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(file.name, style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.import_waiting_for_you_apply_it_only), style = MaterialTheme.typography.bodySmall)
            file.changes.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (file.locked) {
                    Button(onClick = onUnlock, enabled = enabled) { Text(stringResource(R.string.import_enter_password)) }
                } else {
                    Button(onClick = onApply, enabled = enabled) { Text(stringResource(R.string.import_apply)) }
                }
                OutlinedButton(onClick = onRefuse, enabled = enabled) { Text(stringResource(R.string.import_don_t_apply)) }
            }
        }
    }
}

@Composable
private fun PasswordDialog(prompt: PasswordPrompt, busy: Boolean, onSubmit: (CharArray) -> Unit, onDismiss: () -> Unit) {
    var password by remember(prompt) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = SecureDialogProperties,
        title = { Text(stringResource(R.string.import_password)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.import_is_protected_with_a_password, prompt.fileName))
                PasswordField(password, { password = it }, stringResource(R.string.import_password), prompt.error)
                if (busy) Text(stringResource(R.string.import_checking), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = { onSubmit(password.toCharArray()) }, enabled = password.isNotEmpty() && !busy) { Text(stringResource(R.string.import_open)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.import_cancel)) } },
    )
}

/** Before the export picker: an optional password, typed twice. */
@Composable
private fun ExportDialog(onExport: (CharArray?) -> Unit, onDismiss: () -> Unit) {
    var password by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    val problem = when {
        password.isEmpty() -> null
        password.length < MIN_PASSWORD -> stringResource(R.string.import_at_least_characters, MIN_PASSWORD)
        again.isNotEmpty() && again != password -> stringResource(R.string.import_the_passwords_don_t_match)
        else -> null
    }
    val usable = password.length >= MIN_PASSWORD && again == password
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = SecureDialogProperties,
        title = { Text(stringResource(R.string.import_export_to_a_file)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.import_the_file_holds_your_keys_and),
                    style = MaterialTheme.typography.bodySmall,
                )
                PasswordField(password, { password = it }, stringResource(R.string.import_password), null)
                PasswordField(again, { again = it }, stringResource(R.string.import_password_again), problem)
            }
        },
        confirmButton = {
            TextButton(onClick = { onExport(password.toCharArray()) }, enabled = usable) { Text(stringResource(R.string.import_export_with_password)) }
        },
        dismissButton = {
            TextButton(onClick = { onExport(null) }, enabled = password.isEmpty()) { Text(stringResource(R.string.import_without_password)) }
        },
    )
}

@Composable
private fun PasswordField(value: String, onChange: (String) -> Unit, label: String, error: String?) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        isError = error != null,
        supportingText = error?.let { { Text(it) } },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )
}

private const val MIN_PASSWORD = 8

@Composable
private fun HistoryItem(record: ImportRecord) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(record.fileName, style = MaterialTheme.typography.titleSmall)
        val color = if (record.status == ImportStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
        Text("${record.status.label()} · ${TIME.format(record.importedAt)}", color = color, style = MaterialTheme.typography.bodySmall)
        record.counts()?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        record.errors.forEach { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        record.warnings.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

private val TIME: DateTimeFormatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault())

private fun ImportRecord.counts(): String? = listOfNotNull(
    appString(R.string.import_imported_2, profilesImported).takeIf { profilesImported > 0 },
    appString(R.string.import_unchanged, profilesUnchanged).takeIf { profilesUnchanged > 0 },
    appString(R.string.import_removed, profilesRemoved).takeIf { profilesRemoved > 0 },
    appString(R.string.import_failover_group_s_updated, groupsChanged).takeIf { groupsChanged > 0 },
    appString(R.string.import_failover_group_s_removed, groupsRemoved).takeIf { groupsRemoved > 0 },
).takeIf { it.isNotEmpty() }?.joinToString(", ", postfix = appString(R.string.import_profile_s))

internal fun ImportStatus.label() = when (this) {
    ImportStatus.SUCCESS -> appString(R.string.import_imported)
    ImportStatus.PARTIAL -> appString(R.string.import_imported_with_errors)
    ImportStatus.FAILED -> appString(R.string.import_failed)
    ImportStatus.DUPLICATE -> appString(R.string.import_already_imported)
}

/** The per-app screen first; some devices only offer the global list. */
private fun openAllFilesAccess(context: Context) {
    val perApp = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, "package:${context.packageName}".toUri())
    try {
        context.startActivity(perApp)
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
    }
}
