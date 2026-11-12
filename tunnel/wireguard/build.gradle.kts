plugins {
    id("pathfinder.android.library")
    id("pathfinder.hilt")
}

val thirdParty = layout.projectDirectory.dir("../../third_party")
val downloads = thirdParty.dir(".downloads")
val goDir = thirdParty.dir("go")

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
    sourceDir = goDir
    stamp = goDir.file(".prepared-$v")
}

val patchGoRuntime = tasks.register<PatchGoRuntimeClock>("patchGoRuntime") {
    toolchainStamp = prepareGo.flatMap { it.stamp }
    goRoot = goDir
    stamp = goDir.file(".boottime-${libs.versions.go.get()}")
}

// libwg-go.so: wireguard-go plus our JNI API (src/main/go); go.sum pins every module.
val buildWireguardGo = tasks.register<GoSharedLibrary>("buildWireguardGo") {
    group = "build"
    description = "Builds libwg-go.so (wireguard-go) for each ABI"
    goSources = layout.projectDirectory.dir("src/main/go")
    toolchainStamp = patchGoRuntime.flatMap { it.stamp }
    goRoot = goDir
    cacheDir = thirdParty.dir(".gocache")
    ndkDir = androidComponents.sdkComponents.ndkDirectory.map { it.asFile.path }
    // 64-bit phones and the x86_64 emulator, as the other native engines.
    abis = listOf("arm64-v8a", "x86_64")
    minSdk = Sdk.MIN
    libraryName = "wg-go"
    outputDir = layout.buildDirectory.dir("generated/wireguard-go/jniLibs")
}

android {
    ndkVersion = libs.versions.ndk.get()
    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
    }
}

androidComponents.onVariants { variant ->
    variant.sources.jniLibs?.addGeneratedSourceDirectory(buildWireguardGo, GoSharedLibrary::outputDir)
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:secrets"))
    implementation(project(":tunnel:api"))
    implementation(libs.coroutines.android)
}
