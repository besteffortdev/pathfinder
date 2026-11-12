plugins {
    id("pathfinder.android.library")
    id("pathfinder.hilt")
}

// 64-bit phones and the x86_64 emulator. Add "armeabi-v7a" for 32-bit devices (slower builds).
val targetAbis = listOf("arm64-v8a", "x86_64")

val strongswanDir = layout.projectDirectory.dir("../../third_party/strongswan")

val prepareStrongswan = tasks.register<PrepareStrongswan>("prepareStrongswan") {
    group = "build setup"
    description = "Downloads and verifies the strongSwan sources into third_party/strongswan"
    version = libs.versions.strongswan
    tarballSha256 = libs.versions.strongswanTarballSha256
    frontendSha256 = libs.versions.strongswanFrontendSha256
    downloadDir = layout.projectDirectory.dir("../../third_party/.downloads")
    sourceDir = strongswanDir
    stamp = strongswanDir.file(".prepared-" + libs.versions.strongswan.get())
}

val strongswanJava = tasks.register<JavaSources>("strongswanJavaSources") {
    packageName = "org.strongswan.android.logic"
    dependsOn(prepareStrongswan)
    sources.from(PrepareStrongswan.JAVA_HELPERS.map {
        strongswanDir.file("src/frontends/android/app/src/main/java/org/strongswan/android/logic/$it")
    })
    outputDir = layout.buildDirectory.dir("generated/strongswan/java")
}

val buildOpenSsl = tasks.register<BuildStrongswanOpenSsl>("buildStrongswanOpenSsl") {
    cmakeProject = layout.projectDirectory.dir("src/main/openssl")
    abis = targetAbis
    minSdk = Sdk.MIN
    ndkDir = androidComponents.sdkComponents.ndkDirectory
    cmakeBinDir = androidComponents.sdkComponents.sdkDirectory.map { it.dir("cmake/${libs.versions.cmake.get()}/bin") }
    workDir = layout.buildDirectory.dir("intermediates/strongswan-openssl")
    outputDir = layout.buildDirectory.dir("strongswan-openssl")
}

android {
    ndkVersion = libs.versions.ndk.get()
    defaultConfig {
        ndk { abiFilters += targetAbis }
        consumerProguardFiles("consumer-rules.pro")
    }
    // strongSwan's charon + libandroidbridge; see src/main/jni/Android.mk.
    externalNativeBuild {
        ndkBuild { path = file("src/main/jni/Android.mk") }
    }
}

androidComponents.onVariants { variant ->
    variant.sources.java?.addGeneratedSourceDirectory(strongswanJava, JavaSources::outputDir)
}

tasks.configureEach {
    if (name.startsWith("configureNdkBuild") || name.startsWith("buildNdkBuild")) {
        dependsOn(prepareStrongswan, buildOpenSsl)
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:secrets"))
    implementation(project(":core:certs"))
    implementation(project(":tunnel:api"))
    implementation(libs.androidx.annotation)
    implementation(libs.coroutines.android)
}
