/*
 * Gradle tasks for the Go library (tunnel/golib).
 *
 * PatchGoRuntimeClock makes the Go runtime's monotonic clock CLOCK_BOOTTIME on Linux/Android, as
 * WireGuard's own Android build does: with CLOCK_MONOTONIC, time stops while the phone sleeps, so
 * WireGuard's handshake and keepalive timers go stale after deep sleep. It fails if the runtime no
 * longer has the expected instruction, so a Go update gets re-checked.
 *
 * GoSharedLibrary builds with `go build -buildmode=c-shared` per ABI, the NDK's clang as the cgo
 * compiler; modules come from the Go proxy and are checked against the package's go.sum.
 * GoBindings runs gobind as `gomobile bind` does: `go.Seq` plus one Java class per exported type,
 * and a Go package main for GoSharedLibrary.generatedSources.
 */
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.File
import javax.inject.Inject

/** The Go toolchain archive for the build machine, as named on https://go.dev/dl/. */
object GoHost {
    private val os = System.getProperty("os.name").lowercase()
    private val arm = System.getProperty("os.arch").let { it == "aarch64" || it == "arm64" }
    val isWindows = os.startsWith("windows")

    /** "windows-amd64", "linux-amd64", "darwin-arm64", ... */
    val platform = when {
        isWindows -> "windows"
        os.contains("mac") || os.contains("darwin") -> "darwin"
        else -> "linux"
    } + if (arm) "-arm64" else "-amd64"

    val archiveExtension = if (isWindows) "zip" else "tar.gz"

    /** The NDK ships x86_64 host tools only (Rosetta on Apple silicon). */
    val ndkHostTag = when {
        isWindows -> "windows-x86_64"
        platform.startsWith("darwin") -> "darwin-x86_64"
        else -> "linux-x86_64"
    }
}

/** Patches the Go runtime's monotonic clock to CLOCK_BOOTTIME (why: see the file header). */
abstract class PatchGoRuntimeClock : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val toolchainStamp: RegularFileProperty
    @get:Internal abstract val goRoot: DirectoryProperty
    @get:org.gradle.api.tasks.OutputFile abstract val stamp: RegularFileProperty

    @TaskAction
    fun patch() {
        val runtime = goRoot.get().dir("src/runtime").asFile
        val edits = mapOf(
            "sys_linux_arm64.s" to ("MOVW\t\$CLOCK_MONOTONIC, R0" to "MOVW\t\$7, R0 // CLOCK_BOOTTIME"),
            "sys_linux_amd64.s" to ("MOVL\t\$1, DI // CLOCK_MONOTONIC" to "MOVL\t\$7, DI // CLOCK_BOOTTIME"),
        )
        for ((name, edit) in edits) {
            val file = File(runtime, name)
            val text = file.readText()
            if (edit.second in text) continue
            check(text.split(edit.first).size == 2) { "$file: expected exactly one '${edit.first}'; re-check the boottime patch for this Go version" }
            file.writeText(text.replace(edit.first, edit.second))
        }
        stamp.get().asFile.writeText("CLOCK_BOOTTIME\n")
    }
}

/** Builds a Go package as a c-shared JNI library per ABI with the NDK's clang: `<outputDir>/<abi>/lib<name>.so`. */
abstract class GoSharedLibrary : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val goSources: DirectoryProperty

    /** gobind's package main (GoBindings), compiled together with [goSources]. */
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) @get:org.gradle.api.tasks.Optional
    abstract val generatedSources: DirectoryProperty

    /** Added to -ldflags. */
    @get:Input abstract val extraLdflags: ListProperty<String>

    /** Written by the toolchain fetch task once the toolchain is complete. */
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val toolchainStamp: RegularFileProperty
    @get:Internal abstract val goRoot: DirectoryProperty
    /** Module and build caches, kept between builds. */
    @get:Internal abstract val cacheDir: DirectoryProperty

    @get:Input abstract val ndkDir: Property<String>
    @get:Input abstract val abis: ListProperty<String>
    @get:Input abstract val minSdk: Property<Int>
    @get:Input abstract val libraryName: Property<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @get:Inject abstract val exec: ExecOperations
    @get:Inject abstract val fs: FileSystemOperations

    @TaskAction
    fun build() {
        val out = outputDir.get().asFile
        fs.delete { delete(out) }
        val go = goRoot.get().file(if (GoHost.isWindows) "bin/go.exe" else "bin/go").asFile
        val clang = File(ndkDir.get(), "toolchains/llvm/prebuilt/${GoHost.ndkHostTag}/bin/clang" + if (GoHost.isWindows) ".exe" else "")
        check(clang.isFile) { "NDK clang not found: $clang" }
        val cache = cacheDir.get().asFile
        val name = libraryName.get()
        // One package directory: our sources plus the generated ones (both are package main).
        val source = if (!generatedSources.isPresent) goSources.get().asFile else File(temporaryDir, "src").also { dir ->
            fs.sync {
                from(goSources)
                from(generatedSources)
                into(dir)
                duplicatesStrategy = org.gradle.api.file.DuplicatesStrategy.FAIL
            }
        }
        val ldflags = (listOf("-s", "-w", "-buildid=") + extraLdflags.getOrElse(emptyList())).joinToString(" ")
        for (abi in abis.get()) {
            val (goArch, triple) = when (abi) {
                "arm64-v8a" -> "arm64" to "aarch64-linux-android"
                "x86_64" -> "amd64" to "x86_64-linux-android"
                "armeabi-v7a" -> "arm" to "armv7a-linux-androideabi"
                "x86" -> "386" to "i686-linux-android"
                else -> error("unsupported ABI $abi")
            }
            val library = File(out, "$abi/lib$name.so")
            exec.exec {
                workingDir = source
                executable = go.path
                args("build", "-buildmode=c-shared", "-trimpath", "-buildvcs=false", "-ldflags=$ldflags", "-o", library.path, ".")
                environment("GOOS", "android")
                environment("GOARCH", goArch)
                if (goArch == "arm") environment("GOARM", "7")
                environment("CGO_ENABLED", "1")
                environment("CC", "${clang.path} --target=$triple${minSdk.get()}")
                // Android 15+ devices may use 16 KB pages.
                environment("CGO_LDFLAGS", "-Wl,-soname=lib$name.so -Wl,-z,max-page-size=16384")
                environment("GOROOT", goRoot.get().asFile.path)
                environment("GOPATH", File(cache, "path").path)
                environment("GOMODCACHE", File(cache, "mod").path)
                environment("GOCACHE", File(cache, "build").path)
                environment("GOTOOLCHAIN", "local")
                environment("GOFLAGS", "-mod=readonly")
                environment("GOTELEMETRY", "off")
            }
            File(out, "$abi/lib$name.h").delete()
        }
    }
}

/** Runs gobind (version from go.sum) as `gomobile bind` does: Java classes into [javaDir], Go glue into [goDir]. */
abstract class GoBindings : DefaultTask() {
    /** The Go module whose go.mod pins gobind and the bound packages. */
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val goSources: DirectoryProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val toolchainStamp: RegularFileProperty
    @get:Internal abstract val goRoot: DirectoryProperty
    @get:Internal abstract val cacheDir: DirectoryProperty

    @get:Input abstract val packages: ListProperty<String>
    /** Prefix of the generated Java packages. */
    @get:Input abstract val javaPackage: Property<String>
    @get:OutputDirectory abstract val javaDir: DirectoryProperty
    @get:OutputDirectory abstract val goDir: DirectoryProperty

    @get:Inject abstract val exec: ExecOperations
    @get:Inject abstract val fs: FileSystemOperations

    @TaskAction
    fun generate() {
        val bin = goRoot.get().dir("bin").asFile
        val go = File(bin, if (GoHost.isWindows) "go.exe" else "go")
        val cache = cacheDir.get().asFile
        val tool = File(temporaryDir, if (GoHost.isWindows) "gobind.exe" else "gobind")
        val out = File(temporaryDir, "out")
        fs.delete { delete(out) }
        fun org.gradle.process.ExecSpec.goEnvironment() {
            workingDir = goSources.get().asFile
            environment("GOROOT", goRoot.get().asFile.path)
            environment("GOPATH", File(cache, "path").path)
            environment("GOMODCACHE", File(cache, "mod").path)
            environment("GOCACHE", File(cache, "build").path)
            environment("GOTOOLCHAIN", "local")
            environment("GOFLAGS", "-mod=readonly")
            environment("GOTELEMETRY", "off")
            // gobind runs `go list` itself.
            environment("PATH", bin.path + File.pathSeparator + System.getenv("PATH"))
        }
        exec.exec {
            goEnvironment()
            executable = go.path
            args("build", "-trimpath", "-o", tool.path, "golang.org/x/mobile/cmd/gobind")
        }
        exec.exec {
            goEnvironment()
            // Type-check the bound packages as the library will be built.
            environment("GOOS", "android")
            environment("CGO_ENABLED", "1")
            executable = tool.path
            args(listOf("-lang=go,java", "-javapkg=${javaPackage.get()}", "-outdir", out.path) + packages.get())
        }
        fs.sync { from(File(out, "java")); into(javaDir) }
        fs.sync { from(File(out, "src/gobind")); into(goDir) }
    }
}
