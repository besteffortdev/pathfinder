import org.gradle.api.DefaultTask
import org.gradle.api.file.ArchiveOperations
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.file.RelativePath
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.File
import java.net.URI
import java.security.MessageDigest
import javax.inject.Inject

/**
 * Fetches strongSwan into [sourceDir] (like a submodule, but from the signed release):
 * the release tarball (it has the generated sources the NDK build needs) plus the Android
 * frontend's JNI and helper Java sources, which only the tagged source archive has.
 * Both downloads are checked against pinned SHA-256 hashes.
 */
abstract class PrepareStrongswan : DefaultTask() {
    @get:Input abstract val version: Property<String>
    @get:Input abstract val tarballSha256: Property<String>
    @get:Input abstract val frontendSha256: Property<String>
    @get:Internal abstract val downloadDir: DirectoryProperty
    @get:Internal abstract val sourceDir: DirectoryProperty

    /** Written last; the sources are complete when it exists. */
    @get:OutputFile abstract val stamp: RegularFileProperty

    @get:Inject abstract val fs: FileSystemOperations
    @get:Inject abstract val archives: ArchiveOperations

    @TaskAction
    fun prepare() {
        val v = version.get()
        val tarball = download(
            "https://download.strongswan.org/strongswan-$v.tar.bz2",
            downloadDir.file("strongswan-$v.tar.bz2").get().asFile, tarballSha256.get(),
        )
        val frontend = download(
            "https://github.com/strongswan/strongswan/archive/refs/tags/$v.tar.gz",
            downloadDir.file("strongswan-$v-tag.tar.gz").get().asFile, frontendSha256.get(),
        )
        val target = sourceDir.get().asFile
        fs.delete { delete(target) }
        val android = "strongswan-$v/src/frontends/android/app/src/main"
        fs.copy {
            from(archives.tarTree(archives.bzip2(tarball)))
            into(target)
            eachFile { relativePath = RelativePath(true, *relativePath.segments.drop(1).toTypedArray()) }
            includeEmptyDirs = false
        }
        fs.copy {
            from(archives.tarTree(archives.gzip(frontend))) {
                include("$android/jni/**")
                include(JAVA_HELPERS.map { "$android/java/org/strongswan/android/logic/$it" })
            }
            into(target)
            eachFile { relativePath = RelativePath(true, *relativePath.segments.drop(1).toTypedArray()) }
            includeEmptyDirs = false
        }
        stamp.get().asFile.writeText("strongswan $v\n")
    }

    private fun download(url: String, file: File, sha256: String): File {
        if (!file.isFile || sha256(file) != sha256) {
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
        }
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

    companion object {
        /**
         * Java classes libandroidbridge calls into, used as they are (self-contained apart from
         * androidx.annotation). Scheduler has its own version in tunnel/ikev2.
         */
        val JAVA_HELPERS = listOf("NetworkManager.java", "SimpleFetcher.java")
    }
}

/** Copies the strongSwan Java helpers into a generated source directory. */
abstract class StrongswanJavaSources : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val sources: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:Inject abstract val fs: FileSystemOperations

    @TaskAction
    fun copy() {
        fs.sync {
            from(sources)
            into(outputDir.dir("org/strongswan/android/logic"))
        }
    }
}

/**
 * Builds OpenSSL's libcrypto for each ABI with the SDK's CMake and the NDK toolchain, from a
 * small CMake project reusing ics-openvpn's OpenSSL scripts. ndk-build links it as a prebuilt.
 * Ninja keeps it incremental, so the task always runs.
 */
abstract class BuildStrongswanOpenSsl : DefaultTask() {
    @get:Internal abstract val cmakeProject: DirectoryProperty
    @get:Input abstract val abis: ListProperty<String>
    @get:Input abstract val minSdk: Property<Int>
    @get:Internal abstract val ndkDir: DirectoryProperty
    @get:Internal abstract val cmakeBinDir: DirectoryProperty
    @get:Internal abstract val workDir: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:Inject abstract val exec: ExecOperations

    init {
        outputs.upToDateWhen { false }
    }

    @TaskAction
    fun build() {
        val exe = if (System.getProperty("os.name").startsWith("Windows")) ".exe" else ""
        val bin = cmakeBinDir.get().asFile
        val cmake = File(bin, "cmake$exe")
        check(cmake.isFile) { "$cmake missing: install CMake ${bin.parentFile.name} with the SDK manager" }
        val out = outputDir.get().asFile
        for (abi in abis.get()) {
            val work = workDir.dir(abi).get().asFile
            if (!File(work, "build.ninja").isFile) {
                exec.exec {
                    commandLine(
                        cmake.path, "-S", cmakeProject.get().asFile.path, "-B", work.path, "-G", "Ninja",
                        "-DCMAKE_MAKE_PROGRAM=" + File(bin, "ninja$exe").invariantSeparatorsPath,
                        "-DCMAKE_TOOLCHAIN_FILE=" + ndkDir.file("build/cmake/android.toolchain.cmake").get().asFile.invariantSeparatorsPath,
                        "-DANDROID_ABI=$abi",
                        "-DANDROID_PLATFORM=android-${minSdk.get()}",
                        "-DCMAKE_BUILD_TYPE=Release",
                    )
                }
            }
            exec.exec { commandLine(cmake.path, "--build", work.path, "--target", "crypto") }
            val lib = work.walk().first { it.name == "libcrypto.a" }
            lib.copyTo(File(out, "$abi/libcrypto.a"), overwrite = true)
        }
    }
}
