plugins {
    id("pathfinder.android.library")
}

val thirdParty = layout.projectDirectory.dir("../../third_party")
val downloads = thirdParty.dir(".downloads")
val goToolchain = thirdParty.dir("go")
val goCache = thirdParty.dir(".gocache")
val goModule = layout.projectDirectory.dir("src/main/go")

val prepareGo = tasks.register<FetchSourceArchive>("prepareGo") {
    group = "build setup"
    description = "Downloads and verifies the Go toolchain for this machine into third_party/go"
    val v = libs.versions.go.get()
    val file = "go$v.${GoHost.platform}.${GoHost.archiveExtension}"
    val hashKey = "goSha256" + GoHost.platform.split('-').joinToString("") { it.replaceFirstChar(Char::uppercase) }
    url = "https://go.dev/dl/$file"
    sha256 = versionCatalogs.named("libs").findVersion(hashKey)
        .orElseThrow { GradleException("No Go toolchain hash for ${GoHost.platform} ($hashKey in libs.versions.toml)") }
        .requiredVersion
    archive = downloads.file(file)
    sourceDir = goToolchain
    stamp = goToolchain.file(".prepared-$v")
}

val patchGoRuntime = tasks.register<PatchGoRuntimeClock>("patchGoRuntime") {
    toolchainStamp = prepareGo.flatMap { it.stamp }
    goRoot = goToolchain
    stamp = goToolchain.file(".boottime-${libs.versions.go.get()}")
}

// Run the relay's loopback tests on the host with the same pinned Go version as the APK.
tasks.register<Exec>("testWsbridge") {
    group = "verification"
    description = "Tests the WebSocket relay against a local server"
    dependsOn(patchGoRuntime)
    workingDir = goModule.asFile
    executable = goToolchain.file(if (GoHost.isWindows) "bin/go.exe" else "bin/go").asFile.path
    args("test", "-mod=readonly", "-count=1", "-timeout=90s", "./wsbridge")
    environment("GOROOT", goToolchain.asFile.path)
    environment("GOPATH", goCache.dir("path").asFile.path)
    environment("GOMODCACHE", goCache.dir("mod").asFile.path)
    environment("GOCACHE", goCache.dir("build").asFile.path)
    environment("GOTOOLCHAIN", "local")
    environment("GOTELEMETRY", "off")
}

// Java classes and Go glue for the Go packages the app calls through gobind (design 6.6).
val generateGoBindings = tasks.register<GoBindings>("generateGoBindings") {
    group = "build"
    description = "Runs gobind on the mesh VPN clients and the WebSocket relay"
    goSources = goModule
    toolchainStamp = patchGoRuntime.flatMap { it.stamp }
    goRoot = goToolchain
    cacheDir = goCache
    packages = listOf(
        "github.com/netbirdio/netbird/client/android",
        "github.com/tailscale/tailscale-android/libtailscale",
        // The WebSocket relay that carries other engines (app/websocket-chaining-plan.md).
        "pathfinder/golib/wsbridge",
    )
    javaPackage = "com.pathfinder.vpn.tunnel.golib"
    javaDir = layout.buildDirectory.dir("generated/gobind/java")
    goDir = layout.buildDirectory.dir("generated/gobind/go")
}

// libgojni.so: every Go engine in one library (one Go runtime per process). go.sum pins every module.
val buildGoLibrary = tasks.register<GoSharedLibrary>("buildGoLibrary") {
    group = "build"
    description = "Builds libgojni.so (wireguard-go, NetBird, Tailscale) for each ABI"
    goSources = goModule
    generatedSources = generateGoBindings.flatMap { it.goDir }
    // NetBird's Android 11 pidfd workaround go:links to os.checkPidfdOnce, which Go 1.27 no longer
    // exports for linkname; the runtime handles that case itself since 1.24.
    // The version NetBird reports to its dashboard ("development" otherwise, as goreleaser sets it).
    val netbirdVersion = Regex("""github\.com/netbirdio/netbird v(\S+)""")
        .find(goModule.file("go.mod").asFile.readText())?.groupValues?.get(1) ?: error("netbird missing from go.mod")
    // Tailscale's version (its release builds stamp it the same way); "1.105.0" from a pseudo-version.
    val tailscaleVersion = Regex("""tailscale\.com v(\d+\.\d+\.\d+)""")
        .find(goModule.file("go.mod").asFile.readText())?.groupValues?.get(1) ?: error("tailscale.com missing from go.mod")
    extraLdflags = listOf(
        "-checklinkname=0",
        "-X github.com/netbirdio/netbird/version.version=$netbirdVersion",
        "-X tailscale.com/version.shortStamp=$tailscaleVersion",
        "-X tailscale.com/version.longStamp=$tailscaleVersion-pathfinder",
    )
    toolchainStamp = patchGoRuntime.flatMap { it.stamp }
    goRoot = goToolchain
    cacheDir = goCache
    ndkDir = androidComponents.sdkComponents.ndkDirectory.map { it.asFile.path }
    // 64-bit phones and the x86_64 emulator, as the other native engines.
    abis = listOf("arm64-v8a", "x86_64")
    minSdk = Sdk.MIN
    libraryName = "gojni"
    outputDir = layout.buildDirectory.dir("generated/golib/jniLibs")
}

android {
    ndkVersion = libs.versions.ndk.get()
    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
    }
}

androidComponents.onVariants { variant ->
    variant.sources.jniLibs?.addGeneratedSourceDirectory(buildGoLibrary, GoSharedLibrary::outputDir)
    variant.sources.java?.addGeneratedSourceDirectory(generateGoBindings, GoBindings::javaDir)
}
