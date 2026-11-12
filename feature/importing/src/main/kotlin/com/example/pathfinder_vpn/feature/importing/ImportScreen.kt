package com.example.pathfinder_vpn.feature.importing

import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import android.content.ActivityNotFoundException
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import android.content.Context
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import android.content.Intent
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import android.provider.Settings
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.activity.compose.rememberLauncherForActivityResult
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.activity.result.contract.ActivityResultContracts
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.Arrangement
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.Column
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.Row
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.fillMaxSize
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.fillMaxWidth
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.layout.padding
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.rememberScrollState
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.selection.toggleable
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.foundation.verticalScroll
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.Button
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.ExperimentalMaterial3Api
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.HorizontalDivider
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.MaterialTheme
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.OutlinedButton
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.Scaffold
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.Text
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.material3.TextButton
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.designsystem.PathfinderTopBar
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.runtime.Composable
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.runtime.getValue
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.ui.Alignment
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.ui.Modifier
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.ui.platform.LocalContext
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.ui.semantics.Role
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.compose.ui.unit.dp
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.core.net.toUri
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.config.watcher.FolderAccess
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.model.ImportRecord
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import com.example.pathfinder_vpn.core.model.ImportStatus
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import java.time.ZoneId
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import java.time.format.DateTimeFormatter
import com.example.pathfinder_vpn.core.designsystem.PathfinderSwitch
import java.time.format.FormatStyle

/** Provisioning folder status, manual import and import history (design sections 8 and 10.1). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportScreen(onBack: () -> Unit, viewModel: ImportViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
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
                is FolderAccess.AllFiles -> Text("Watched with all files access. New files are imported automatically.")
                is FolderAccess.PickedFolder -> Text("Using the folder you picked. It is checked every 15 minutes and when you open this screen.")
                FolderAccess.None -> Text("The app cannot read the folder yet.", color = MaterialTheme.colorScheme.error)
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
            state.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }

            HorizontalDivider()
            Text("History", style = MaterialTheme.typography.titleMedium)
            if (state.history.isEmpty()) Text("No imports yet.")
            state.history.forEach { HistoryItem(it) }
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
