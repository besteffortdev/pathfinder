package com.example.pathfinder_vpn.config.watcher

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.example.pathfinder_vpn.config.format.ProvisioningParser
import com.example.pathfinder_vpn.config.importer.ImportPipeline
import com.example.pathfinder_vpn.config.managed.ManagedPolicyRepository
import com.example.pathfinder_vpn.core.datastore.SettingsRepository
import com.example.pathfinder_vpn.core.model.ImportRecord
import com.example.pathfinder_vpn.core.model.ImportStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
            process(entries.filter { ProvisioningParser.isProvisioningFile(it.name) })
        }
    }

    private suspend fun process(candidates: List<Entry>): List<ImportRecord> {
        if (candidates.isEmpty()) return emptyList()
        // Skip files the MDM is still writing; the next trigger picks them up.
        val sizes = candidates.associateWith { it.size() }
        delay(STABLE_MS)
        val deleteAfter = policy.policy.value.deleteAfterImport ?: settings.settings.first().deleteImportedFiles
        return candidates.filter { it.size() == sizes[it] }.map { entry ->
            val record = try {
                if (sizes.getValue(entry) > MAX_BYTES) {
                    pipeline.reject(entry.name, "The file is larger than 1 MB")
                } else {
                    pipeline.import(entry.name, entry.read())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                pipeline.reject(entry.name, "The file could not be read: ${e.message}")
            }
            dispose(entry, record, deleteAfter)
            record
        }
    }

    private fun dispose(entry: Entry, record: ImportRecord, deleteAfter: Boolean) {
        val stamped = "${LocalDateTime.now().format(STAMP)}-${entry.name}"
        runCatching {
            when {
                record.status == ImportStatus.FAILED -> {
                    entry.moveTo(FAILED_DIR, stamped)
                    entry.writeNote(FAILED_DIR, "$stamped.error.txt", record.errors.joinToString("\n"))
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
