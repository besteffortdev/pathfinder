import org.gradle.api.DefaultTask
import org.gradle.api.file.ArchiveOperations
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.file.RelativePath
import org.gradle.api.logging.Logger
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.net.URI
import java.security.MessageDigest
import javax.inject.Inject

/**
 * Fetches a source release (.tar.gz or .zip) into [sourceDir] (like a submodule, but from the
 * release archive), dropping its top-level directory. The download is checked against a pinned
 * SHA-256. Also used for the Go toolchain.
 */
abstract class FetchSourceArchive : DefaultTask() {
    @get:Input abstract val url: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:Internal abstract val archive: RegularFileProperty
    @get:Internal abstract val sourceDir: DirectoryProperty

    /** Written last; the sources are complete when it exists. */
    @get:OutputFile abstract val stamp: RegularFileProperty

    @get:Inject abstract val fs: FileSystemOperations
    @get:Inject abstract val archives: ArchiveOperations

    @TaskAction
    fun fetch() {
        val file = downloadVerified(url.get(), archive.get().asFile, sha256.get(), logger)
        val target = sourceDir.get().asFile
        fs.delete { delete(target) }
        fs.copy {
            from(if (file.name.endsWith(".zip")) archives.zipTree(file) else archives.tarTree(archives.gzip(file)))
            into(target)
            eachFile { relativePath = stripFirst(relativePath) }
            includeEmptyDirs = false
        }
        stamp.get().asFile.writeText(url.get() + "\n")
    }
}

/** Copies Java sources of a fetched project into a generated source directory. */
abstract class JavaSources : DefaultTask() {
    @get:Input abstract val packageName: Property<String>
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val sources: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:Inject abstract val fs: FileSystemOperations

    @TaskAction
    fun copy() {
        fs.sync {
            from(sources)
            into(outputDir.dir(packageName.get().replace('.', '/')))
        }
    }
}

internal fun stripFirst(path: RelativePath) = RelativePath(path.isFile, *path.segments.drop(1).toTypedArray())

/** Downloads [url] to [file] unless it is already there with the expected hash. */
internal fun downloadVerified(url: String, file: File, sha256: String, logger: Logger): File {
    if (file.isFile && sha256(file) == sha256) return file
    file.parentFile.mkdirs()
    logger.lifecycle("Downloading $url")
    val partial = File(file.path + ".part")
    URI(url).toURL().openStream().use { input -> partial.outputStream().use { input.copyTo(it) } }
    val actual = sha256(partial)
    if (actual != sha256) {
        partial.delete()
        error("$url: SHA-256 $actual, expected $sha256")
    }
    file.delete()
    check(partial.renameTo(file)) { "cannot rename $partial" }
    return file
}

private fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(1 shl 16)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
