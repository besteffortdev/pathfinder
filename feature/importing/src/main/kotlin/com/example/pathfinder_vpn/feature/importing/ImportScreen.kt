package com.example.pathfinder_vpn.feature.importing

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
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.designsystem.PathfinderTopBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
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
        if (uri != null) viewModel.exportTo(context.contentResolver, uri)
    }

    Scaffold(
        topBar = {
            PathfinderTopBar(
                title = { Text("Import") },
                navigationIcon = { TextButton(onClick = onBack) { Text("Back") } },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Provisioning folder", style = MaterialTheme.typography.titleMedium)
            Text(state.folderPath, style = MaterialTheme.typography.bodySmall)
            when (state.access) {
                is FolderAccess.AllFiles -> Text("Watched with all files access.")
                is FolderAccess.PickedFolder -> Text("Using the folder you picked. It is checked every 15 minutes and when you open this screen.")
                FolderAccess.None -> Text("The app cannot read the folder yet.", color = MaterialTheme.colorScheme.error)
            }
            Text(
                if (signedOnly) {
                    "Files signed by your organization apply on their own; others are refused."
                } else {
                    "Other apps can put files in this folder, so each new file waits here until you apply it."
                },
                style = MaterialTheme.typography.bodySmall,
            )
            pending.forEach { file ->
                PendingItem(file, enabled = !state.busy, onApply = { viewModel.approve(file) }, onRefuse = { viewModel.refuse(file) })
            }
            if (state.access !is FolderAccess.AllFiles) {
                Button(onClick = { openAllFilesAccess(context) }, modifier = Modifier.fillMaxWidth()) { Text("Allow all files access") }
                OutlinedButton(onClick = { folderPicker.launch(null) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (state.access is FolderAccess.PickedFolder) "Pick another folder" else "Pick the folder instead")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = viewModel::scanNow, enabled = state.access != FolderAccess.None && !state.busy) { Text("Scan now") }
                // Provisioning files have no registered MIME type, so the picker cannot be filtered.
                OutlinedButton(onClick = { filePicker.launch(arrayOf("*/*")) }, enabled = !state.busy) { Text("Import a file") }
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
                    Text("Delete files after import")
                    Text(
                        if (state.deleteLocked) "Set by your organization." else "Recommended: the files contain keys. When off, they move to processed/.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                PathfinderSwitch(checked = state.deleteAfterImport, onCheckedChange = null, enabled = !state.deleteLocked)
            }

            HorizontalDivider()
            Text("Export", style = MaterialTheme.typography.titleMedium)
            Text(
                "Saves your profiles, failover groups, firewall rules, ad blocking and default connection as a provisioning file, " +
                    "to import with \"Import a file\" or the provisioning folder on another device. Profiles from your organization are left out. " +
                    "Don't save it in the provisioning folder, or this device imports it again.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(onClick = { exportPicker.launch(viewModel.exportFileName()) }, enabled = !state.busy) { Text("Export to a file") }
            state.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }

            HorizontalDivider()
            Text("History", style = MaterialTheme.typography.titleMedium)
            if (state.history.isEmpty()) Text("No imports yet.")
            state.history.forEach { HistoryItem(it) }
        }
    }
}

@Composable
private fun PendingItem(file: PendingFile, enabled: Boolean, onApply: () -> Unit, onRefuse: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(file.name, style = MaterialTheme.typography.titleSmall)
            Text("Waiting for you. Apply it only if you expected it from your organization or yourself:", style = MaterialTheme.typography.bodySmall)
            file.changes.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = onApply, enabled = enabled) { Text("Apply") }
                OutlinedButton(onClick = onRefuse, enabled = enabled) { Text("Don't apply") }
            }
        }
    }
}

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
    "$profilesImported imported".takeIf { profilesImported > 0 },
    "$profilesUnchanged unchanged".takeIf { profilesUnchanged > 0 },
    "$profilesRemoved removed".takeIf { profilesRemoved > 0 },
    "$groupsChanged failover group(s) updated".takeIf { groupsChanged > 0 },
    "$groupsRemoved failover group(s) removed".takeIf { groupsRemoved > 0 },
).takeIf { it.isNotEmpty() }?.joinToString(", ", postfix = " profile(s)")

internal fun ImportStatus.label() = when (this) {
    ImportStatus.SUCCESS -> "Imported"
    ImportStatus.PARTIAL -> "Imported with errors"
    ImportStatus.FAILED -> "Failed"
    ImportStatus.DUPLICATE -> "Already imported"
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
