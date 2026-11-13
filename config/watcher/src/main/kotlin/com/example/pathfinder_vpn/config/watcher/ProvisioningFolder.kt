package com.example.pathfinder_vpn.config.watcher

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.example.pathfinder_vpn.config.format.ProvisioningParser
import com.example.pathfinder_vpn.config.format.ProvisioningSignature
import com.example.pathfinder_vpn.config.format.ProvisioningSummary
import com.example.pathfinder_vpn.config.importer.ImportPipeline
import com.example.pathfinder_vpn.config.managed.ManagedPolicyRepository
import com.example.pathfinder_vpn.core.datastore.SettingsRepository
import com.example.pathfinder_vpn.core.model.ImportRecord
import com.example.pathfinder_vpn.core.model.ImportStatus
import com.example.pathfinder_vpn.core.model.ProfileSource
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** How the app currently reaches the provisioning folder (design section 8). */
sealed interface FolderAccess {
    /** All files access: plain file paths, watched with FileObserver. */
    data class AllFiles(val dir: File) : FolderAccess

    /** A folder the user picked in the system picker: scans only. */
    data class PickedFolder(val uri: Uri) : FolderAccess

    data object None : FolderAccess
}

/** A folder file the user has to approve: [changes] says what applying it would do. */
data class PendingFile(val name: String, val sha256: String, val changes: List<String>)

@Singleton
class ProvisioningFolder @Inject internal constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    private val pipeline: ImportPipeline,
    private val policy: ManagedPolicyRepository,
) {
    /** The provisioning_directory managed key, else Documents/VpnProvisioning. */
    @Suppress("DEPRECATION") // still the way to name a path that all files access can open
    val directory: File
        get() = policy.policy.value.provisioningDirectory?.let(::File)
            ?: File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "VpnProvisioning")

    private val mutex = Mutex()

    suspend fun access(): FolderAccess {
        if (Environment.isExternalStorageManager()) return FolderAccess.AllFiles(directory)
        val tree = settings.settings.first().provisioningTreeUri?.let(Uri::parse) ?: return FolderAccess.None
        val granted = context.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission && it.isWritePermission }
        return if (granted) FolderAccess.PickedFolder(tree) else FolderAccess.None
    }

    /** Write access too: imported files are deleted or moved, since they hold keys. */
    suspend fun usePickedFolder(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(uri, flags)
        val previous = settings.settings.first().provisioningTreeUri?.let(Uri::parse)
        if (previous != null && previous != uri) {
            runCatching { context.contentResolver.releasePersistableUriPermission(previous, flags) }
        }
        settings.setProvisioningTreeUri(uri.toString())
    }

    private val pendingFiles = MutableStateFlow<List<PendingFile>>(emptyList())

    /**
     * Folder files waiting for the user: any app can create files in Documents/ without a
     * permission, so without the organization's signing key nothing there applies unseen.
     */
    val pending: StateFlow<List<PendingFile>> = pendingFiles

    // Content ids (SHA-256) the user decided on; guarded by [mutex].
    private val approved = mutableSetOf<String>()
    private val refused = mutableSetOf<String>()

    /** Applies [file] if the folder still holds exactly the content the user saw. */
    suspend fun approve(file: PendingFile): List<ImportRecord> {
        mutex.withLock { approved += file.sha256 }
        return scan()
    }

    /** Moves [file] to failed/ without applying it. */
    suspend fun refuse(file: PendingFile): List<ImportRecord> {
        mutex.withLock { refused += file.sha256 }
        return scan()
    }

    /** Imports every new provisioning file in the folder. Safe to call from several triggers. */
    suspend fun scan(): List<ImportRecord> = mutex.withLock {
        withContext(Dispatchers.IO) {
            val entries = when (val access = access()) {
                is FolderAccess.AllFiles -> access.dir.apply { mkdirs() }.listFiles().orEmpty().filter { it.isFile }.map(::FileEntry)
                is FolderAccess.PickedFolder -> DocumentFile.fromTreeUri(context, access.uri)?.let { tree ->
                    tree.listFiles().filter { it.isFile }.map { DocEntry(context, tree, it) }
                }.orEmpty()
                FolderAccess.None -> emptyList()
            }
            val signatures = entries.filter { it.name.endsWith(ProvisioningSignature.SUFFIX) }.associateBy { it.name }
            process(entries.filter { ProvisioningParser.isProvisioningFile(it.name) }, signatures)
        }
    }

    private suspend fun process(candidates: List<Entry>, signatures: Map<String, Entry>): List<ImportRecord> {
        if (candidates.isEmpty()) {
            pendingFiles.value = emptyList()
            return emptyList()
        }
        // Skip files the MDM is still writing; the next trigger picks them up.
        val sizes = candidates.associateWith { it.size() }
        delay(STABLE_MS)
        val deleteAfter = policy.policy.value.deleteAfterImport ?: settings.settings.first().deleteImportedFiles
        val signingKey = policy.policy.value.provisioningSigningKey
        val held = mutableListOf<PendingFile>()
        val (settled, unsettled) = candidates.partition { it.size() == sizes[it] }
        val records = settled.mapNotNull { entry ->
            val signature = signatures[entry.name + ProvisioningSignature.SUFFIX]
            val record = try {
                if (sizes.getValue(entry) > MAX_BYTES) {
                    pipeline.reject(entry.name, "The file is larger than 1 MB")
                } else {
                    val bytes = entry.read()
                    when (val trust = trust(bytes, signature, signingKey)) {
                        Trust.Apply -> pipeline.import(entry.name, bytes)
                        is Trust.Refuse -> pipeline.reject(entry.name, trust.reason)
                        Trust.Hold -> null.also { held += pendingFile(entry.name, bytes) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                pipeline.reject(entry.name, "The file could not be read: ${e.message}")
            }
            record?.also {
                dispose(entry, it, deleteAfter)
                signature?.let { sig -> dispose(sig, it, deleteAfter) }
            }
        }
        // Files still being written stay listed until they settle.
        pendingFiles.value = held + pendingFiles.value.filter { old -> unsettled.any { it.name == old.name } }
        return records
    }

    private suspend fun trust(bytes: ByteArray, signature: Entry?, signingKey: String?): Trust {
        if (signingKey != null) {
            val key = ProvisioningSignature.publicKey(signingKey)
                ?: return Trust.Refuse("provisioning_signing_key is not a valid public key, so no folder file can be trusted")
            val sig = signature ?: return Trust.Refuse("Not signed: your organization only accepts files with a matching .sig file")
            return if (ProvisioningSignature.verify(bytes, sig.read(), key)) {
                Trust.Apply
            } else {
                Trust.Refuse("The signature does not match the file or your organization's key")
            }
        }
        val id = pipeline.contentId(bytes)
        return when {
            refused.remove(id) -> Trust.Refuse("Not applied: you chose not to apply it")
            approved.remove(id) -> Trust.Apply
            // Re-delivered content changes nothing; the pipeline records it as a duplicate.
            pipeline.isLastImport(bytes) -> Trust.Apply
            else -> Trust.Hold
        }
    }

    private fun pendingFile(name: String, bytes: ByteArray): PendingFile {
        val parsed = ProvisioningParser.parse(bytes.decodeToString(), ProfileSource.FILE_IMPORT, Instant.now())
        return PendingFile(
            name = name,
            sha256 = pipeline.contentId(bytes),
            changes = parsed.fold(
                onSuccess = { ProvisioningSummary.describe(it).ifEmpty { listOf("Changes nothing") } },
                onFailure = { listOf("The file can't be read: ${it.message}") },
            ),
        )
    }

    private sealed interface Trust {
        data object Apply : Trust
        data object Hold : Trust
        data class Refuse(val reason: String) : Trust
    }

    private fun dispose(entry: Entry, record: ImportRecord, deleteAfter: Boolean) {
        val stamped = "${LocalDateTime.now().format(STAMP)}-${entry.name}"
        runCatching {
            when {
                record.status == ImportStatus.FAILED -> {
                    entry.moveTo(FAILED_DIR, stamped)
                    if (!entry.name.endsWith(ProvisioningSignature.SUFFIX)) {
                        entry.writeNote(FAILED_DIR, "$stamped.error.txt", record.errors.joinToString("\n"))
                    }
                }
                deleteAfter -> entry.delete()
                else -> entry.moveTo(PROCESSED_DIR, stamped)
            }
        }
    }

    private companion object {
        const val STABLE_MS = 1_000L
        const val MAX_BYTES = 1L shl 20
        const val PROCESSED_DIR = "processed"
        const val FAILED_DIR = "failed"
        val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    }
}

/** A file in the folder, reached by path or through the Storage Access Framework. */
private interface Entry {
    val name: String
    fun size(): Long
    fun read(): ByteArray
    fun delete(): Boolean
    fun moveTo(subfolder: String, newName: String): Boolean
    fun writeNote(subfolder: String, fileName: String, text: String)
}

private class FileEntry(private val file: File) : Entry {
    override val name: String = file.name
    override fun size() = file.length()
    override fun read() = file.readBytes()
    override fun delete() = file.delete()
    override fun moveTo(subfolder: String, newName: String) = file.renameTo(File(dir(subfolder), newName))
    override fun writeNote(subfolder: String, fileName: String, text: String) = File(dir(subfolder), fileName).writeText(text)
    private fun dir(subfolder: String) = File(file.parentFile, subfolder).apply { mkdirs() }
}

private class DocEntry(private val context: Context, private val tree: DocumentFile, private val doc: DocumentFile) : Entry {
    private val resolver get() = context.contentResolver
    override val name: String = doc.name.orEmpty()
    override fun size() = doc.length()
    override fun read() = resolver.openInputStream(doc.uri)?.use { it.readBytes() } ?: throw IOException("cannot open $name")
    override fun delete() = doc.delete()

    override fun moveTo(subfolder: String, newName: String): Boolean {
        val dir = dir(subfolder) ?: return false
        val moved = runCatching { DocumentsContract.moveDocument(resolver, doc.uri, tree.uri, dir.uri) }.getOrNull()
        if (moved != null) {
            runCatching { DocumentsContract.renameDocument(resolver, moved, newName) }
            return true
        }
        // Not every provider can move: copy, then delete the original.
        val copy = dir.createFile("application/octet-stream", newName) ?: return false
        resolver.openOutputStream(copy.uri)?.use { it.write(read()) } ?: return false
        return doc.delete()
    }

    override fun writeNote(subfolder: String, fileName: String, text: String) {
        val note = dir(subfolder)?.createFile("text/plain", fileName) ?: return
        resolver.openOutputStream(note.uri)?.use { it.write(text.toByteArray()) }
    }

    private fun dir(subfolder: String) =
        tree.findFile(subfolder)?.takeIf { it.isDirectory } ?: tree.createDirectory(subfolder)
}
