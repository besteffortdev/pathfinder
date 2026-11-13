package com.example.pathfinder_vpn.feature.importing

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.pathfinder_vpn.config.importer.ImportPipeline
import com.example.pathfinder_vpn.config.importer.ProvisioningExporter
import com.example.pathfinder_vpn.config.managed.ManagedPolicyRepository
import com.example.pathfinder_vpn.config.watcher.FolderAccess
import com.example.pathfinder_vpn.config.watcher.PendingFile
import com.example.pathfinder_vpn.config.watcher.ProvisioningFolder
import com.example.pathfinder_vpn.config.watcher.ProvisioningWatcher
import com.example.pathfinder_vpn.core.database.ImportHistoryRepository
import com.example.pathfinder_vpn.core.datastore.SettingsRepository
import com.example.pathfinder_vpn.core.model.ImportRecord
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ImportUiState(
    val access: FolderAccess = FolderAccess.None,
    val folderPath: String = "",
    val deleteAfterImport: Boolean = true,
    /** delete_after_import is set by the MDM. */
    val deleteLocked: Boolean = false,
    val history: List<ImportRecord> = emptyList(),
    val busy: Boolean = false,
    val message: String? = null,
)

@HiltViewModel
class ImportViewModel @Inject constructor(
    private val folder: ProvisioningFolder,
    private val watcher: ProvisioningWatcher,
    private val pipeline: ImportPipeline,
    private val exporter: ProvisioningExporter,
    private val settings: SettingsRepository,
    policy: ManagedPolicyRepository,
    history: ImportHistoryRepository,
) : ViewModel() {
    /** Folder files waiting for the user to apply them. */
    val pending: StateFlow<List<PendingFile>> = folder.pending

    /** The MDM set provisioning_signing_key: folder files need its signature instead of approval. */
    val signedOnly: StateFlow<Boolean> = policy.policy.map { it.provisioningSigningKey != null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val access = MutableStateFlow<FolderAccess>(FolderAccess.None)
    private val busy = MutableStateFlow(false)
    private val message = MutableStateFlow<String?>(null)

    val uiState: StateFlow<ImportUiState> =
        combine(access, deletion(settings, policy), history.observeRecent(), busy, message) { access, (delete, locked), history, busy, message ->
            ImportUiState(access, folder.directory.path, delete, locked, history, busy, message)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ImportUiState(folderPath = folder.directory.path))

    /** On every resume: the user may have just granted all files access in Settings. */
    fun refresh() {
        viewModelScope.launch {
            access.value = folder.access()
            watcher.refresh()
        }
    }

    fun scanNow() = run {
        val records = folder.scan()
        message.value = if (records.isEmpty()) "No new files in the folder" else "Processed ${records.size} file(s)"
    }

    fun approve(file: PendingFile) = run {
        val record = folder.approve(file).firstOrNull { it.fileName == file.name }
        message.value = record?.let { "${it.fileName}: ${it.status.label()}" } ?: "${file.name} changed or is gone, so it was not applied"
    }

    fun refuse(file: PendingFile) = run {
        folder.refuse(file)
        message.value = "${file.name} was not applied and moved to failed/"
    }

    fun usePickedFolder(uri: Uri) = run {
        folder.usePickedFolder(uri)
        access.value = folder.access()
        watcher.refresh()
    }

    /** A file picked by hand is left where it is: the user owns it. */
    fun importFile(resolver: ContentResolver, uri: Uri) = run {
        val (name, bytes) = withContext(Dispatchers.IO) { resolver.read(uri) }
        val record = if (bytes == null) pipeline.reject(name, "The file is larger than 1 MB") else pipeline.import(name, bytes)
        message.value = "${record.fileName}: ${record.status.label()}. It contains keys, so delete it once you are done."
    }

    /** Writes the user's profiles to a file the user picked, in the format "Import a file" reads. */
    fun exportTo(resolver: ContentResolver, uri: Uri) = run {
        val file = exporter.export()
        withContext(Dispatchers.IO) {
            (resolver.openOutputStream(uri, "wt") ?: error("The file could not be written")).use { it.write(file.text.toByteArray()) }
        }
        val counts = listOfNotNull(
            "${file.profiles} profile(s)",
            "${file.groups} failover group(s)".takeIf { file.groups > 0 },
            "${file.rules} firewall rule(s)".takeIf { file.rules > 0 },
        ).joinToString(", ")
        message.value = (listOf("Exported $counts. The file contains your keys and passwords in clear text: keep it private and delete it once imported.") + file.notes)
            .joinToString("\n")
    }

    fun exportFileName(): String = "pathfinder-${LocalDate.now()}.vpnconf.json"

    fun setDeleteAfterImport(delete: Boolean) {
        viewModelScope.launch { settings.setDeleteImportedFiles(delete) }
    }

    private fun run(block: suspend () -> Unit) {
        if (busy.value) return
        busy.value = true
        message.value = null
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = e.message ?: "Something went wrong"
            } finally {
                busy.value = false
            }
        }
    }
}

/** (delete after import, set by the MDM). Managed config wins over the user's switch. */
private fun deletion(settings: SettingsRepository, policy: ManagedPolicyRepository) =
    combine(settings.settings, policy.policy) { s, p -> (p.deleteAfterImport ?: s.deleteImportedFiles) to (p.deleteAfterImport != null) }

private const val MAX_BYTES = 1 shl 20

/** Display name and contents, or null contents when the file is over the size limit. */
private fun ContentResolver.read(uri: Uri): Pair<String, ByteArray?> {
    val name = query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    } ?: "picked file"
    val buffer = ByteArray(MAX_BYTES + 1)
    var size = 0
    (openInputStream(uri) ?: error("The file could not be opened")).use { input ->
        while (size < buffer.size) {
            val read = input.read(buffer, size, buffer.size - size)
            if (read < 0) break
            size += read
        }
    }
    return name to buffer.copyOf(size).takeIf { size <= MAX_BYTES }
}
