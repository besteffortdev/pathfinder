package com.pathfinder.vpn.feature.importing

import com.pathfinder.vpn.core.designsystem.appString
import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pathfinder.vpn.config.format.ProvisioningCrypto
import com.pathfinder.vpn.config.format.ProvisioningException
import com.pathfinder.vpn.config.format.ProvisioningPasswordException
import com.pathfinder.vpn.config.importer.ImportPipeline
import com.pathfinder.vpn.config.importer.OpenedFile
import com.pathfinder.vpn.config.importer.ProvisioningOpener
import com.pathfinder.vpn.config.importer.ProvisioningExporter
import com.pathfinder.vpn.config.managed.ManagedPolicyRepository
import com.pathfinder.vpn.config.watcher.FolderAccess
import com.pathfinder.vpn.config.watcher.PendingFile
import com.pathfinder.vpn.config.watcher.ProvisioningFolder
import com.pathfinder.vpn.config.watcher.ProvisioningWatcher
import com.pathfinder.vpn.core.database.ImportHistoryRepository
import com.pathfinder.vpn.core.datastore.SettingsRepository
import com.pathfinder.vpn.core.model.ImportRecord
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

/** A password-protected file: one picked by hand ([bytes]) or one in the folder ([pending]). */
class PasswordPrompt internal constructor(
    val fileName: String,
    val error: String? = null,
    internal val bytes: ByteArray? = null,
    internal val pending: PendingFile? = null,
) {
    internal fun copy(error: String?) = PasswordPrompt(fileName, error, bytes, pending)
}

@HiltViewModel
class ImportViewModel @Inject constructor(
    private val savedState: SavedStateHandle,
    private val folder: ProvisioningFolder,
    private val watcher: ProvisioningWatcher,
    private val pipeline: ImportPipeline,
    private val opener: ProvisioningOpener,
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

    private val prompt = MutableStateFlow<PasswordPrompt?>(null)

    /** A password-protected file waiting for its password. */
    val passwordPrompt: StateFlow<PasswordPrompt?> = prompt
    private var exportPassword: CharArray? = null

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
        message.value = if (records.isEmpty()) appString(R.string.import_no_new_files_in_the_folder) else appString(R.string.import_processed_file_s, records.size)
    }

    fun approve(file: PendingFile) = run {
        val record = folder.approve(file).firstOrNull { it.fileName == file.name }
        message.value = record?.let { "${it.fileName}: ${it.status.label()}" } ?: appString(R.string.import_changed_or_is_gone_so_it, file.name)
    }

    fun refuse(file: PendingFile) = run {
        folder.refuse(file)
        message.value = appString(R.string.import_was_not_applied_and_moved_to, file.name)
    }

    fun usePickedFolder(uri: Uri) = run {
        folder.usePickedFolder(uri)
        access.value = folder.access()
        watcher.refresh()
    }

    /** A file picked by hand is left where it is: the user owns it. A password-protected one asks first. */
    fun importFile(resolver: ContentResolver, uri: Uri) = run {
        val (name, bytes) = withContext(Dispatchers.IO) { resolver.read(uri) }
        if (bytes == null) {
            val record = pipeline.reject(name, appString(R.string.import_the_file_is_larger_than_1))
            message.value = "${record.fileName}: ${record.status.label()}."
            return@run
        }
        val record = when (val opened = withContext(Dispatchers.Default) { opener.open(bytes) }) {
            OpenedFile.NeedsPassword -> {
                prompt.value = PasswordPrompt(name, bytes = bytes)
                return@run
            }
            is OpenedFile.Refused -> pipeline.reject(name, opened.reason).also {
                message.value = "$name: ${opened.reason}"
                return@run
            }
            is OpenedFile.Clear -> pipeline.import(name, opened.bytes)
        }
        message.value = appString(R.string.import_it_contains_keys_so_delete_it, record.fileName, record.status.label())
    }

    /** Asks for the password of a locked folder file. */
    fun unlock(file: PendingFile) {
        prompt.value = PasswordPrompt(file.name, pending = file)
    }

    fun cancelPassword() {
        prompt.value = null
    }

    /** Opens the file [passwordPrompt] asks about; a wrong password asks again. */
    fun submitPassword(password: CharArray) = run {
        val asked = prompt.value ?: return@run
        try {
            if (asked.pending != null) {
                val error = folder.unlock(asked.pending, password)
                prompt.value = error?.let { asked.copy(error = it) }
                if (error == null) message.value = appString(R.string.import_is_unlocked_check_what_it_changes, asked.fileName)
                return@run
            }
            val clear = try {
                withContext(Dispatchers.Default) { ProvisioningCrypto.decrypt(asked.bytes!!.decodeToString(), password) }
            } catch (e: ProvisioningPasswordException) {
                prompt.value = asked.copy(error = e.message)
                return@run
            } catch (e: ProvisioningException) {
                prompt.value = null
                message.value = "${asked.fileName}: ${e.message}"
                return@run
            }
            prompt.value = null
            val record = pipeline.import(asked.fileName, clear.toByteArray())
            message.value = "${record.fileName}: ${record.status.label()}."
        } finally {
            password.fill(' ')
        }
    }

    /** Set just before the export picker opens; null exports in clear text. */
    fun setExportPassword(password: CharArray?) {
        exportPassword?.fill(' ')
        exportPassword = password?.takeIf { it.isNotEmpty() }
        savedState[EXPORT_IN_CLEAR] = exportPassword == null
    }

    /** Writes the user's profiles to a file the user picked, in the format "Import a file" reads. */
    fun exportTo(resolver: ContentResolver, uri: Uri?) = run {
        val password = exportPassword
        exportPassword = null
        try {
            if (uri == null) return@run
            // Android may end the process behind the file picker: the password is gone then, the wish for one isn't.
            if (password == null && savedState.get<Boolean>(EXPORT_IN_CLEAR) != true) {
                message.value = appString(R.string.import_export_password_lost)
                return@run
            }
            val file = exporter.export()
            val text = password?.let { withContext(Dispatchers.Default) { ProvisioningCrypto.encrypt(file.text, it) } } ?: file.text
            withContext(Dispatchers.IO) {
                (resolver.openOutputStream(uri, "wt") ?: error(appString(R.string.import_the_file_could_not_be_written))).use { it.write(text.toByteArray()) }
            }
            val counts = listOfNotNull(
                appString(R.string.import_profile_s_2, file.profiles),
                appString(R.string.import_failover_group_s, file.groups).takeIf { file.groups > 0 },
                appString(R.string.import_firewall_rule_s, file.rules).takeIf { file.rules > 0 },
            ).joinToString(", ")
            val protection = if (password != null) {
                appString(R.string.import_the_file_is_protected_with_your)
            } else {
                appString(R.string.import_the_file_contains_your_keys_and)
            }
            message.value = (listOf(appString(R.string.import_exported, counts, protection)) + file.notes).joinToString("\n")
        } finally {
            password?.fill(' ')
        }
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
                message.value = e.message ?: appString(R.string.import_something_went_wrong)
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
    } ?: appString(R.string.import_picked_file)
    val buffer = ByteArray(MAX_BYTES + 1)
    var size = 0
    (openInputStream(uri) ?: error(appString(R.string.import_the_file_could_not_be_opened))).use { input ->
        while (size < buffer.size) {
            val read = input.read(buffer, size, buffer.size - size)
            if (read < 0) break
            size += read
        }
    }
    return name to buffer.copyOf(size).takeIf { size <= MAX_BYTES }
}

/** Saved with the screen: the user chose an export without a password. */
private const val EXPORT_IN_CLEAR = "export_in_clear"
