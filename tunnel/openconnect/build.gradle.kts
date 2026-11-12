plugins {
    id("pathfinder.android.library")
    id("pathfinder.hilt")
}

val thirdParty = layout.projectDirectory.dir("../../third_party")
val openconnectDir = thirdParty.dir("openconnect")
val downloads = thirdParty.dir(".downloads")

val prepareOpenconnect = tasks.register<FetchSourceArchive>("prepareOpenconnect") {
    group = "build setup"
    description = "Downloads and verifies the OpenConnect sources into third_party/openconnect"
    val v = libs.versions.openconnect.get()
    url = "https://www.infradead.org/openconnect/download/openconnect-$v.tar.gz"
    sha256 = libs.versions.openconnectSha256
    archive = downloads.file("openconnect-$v.tar.gz")
    sourceDir = openconnectDir
    stamp = openconnectDir.file(".prepared-$v")
}

val prepareLibxml2 = tasks.register<FetchSourceArchive>("prepareLibxml2") {
    group = "build setup"
    description = "Downloads and verifies the libxml2 sources into third_party/libxml2"
    val v = libs.versions.libxml2.get()
    url = "https://gitlab.gnome.org/GNOME/libxml2/-/archive/v$v/libxml2-v$v.tar.gz"
    sha256 = libs.versions.libxml2Sha256
    archive = downloads.file("libxml2-v$v.tar.gz")
    sourceDir = thirdParty.dir("libxml2")
    stamp = thirdParty.file("libxml2/.prepared-$v")
}

// The LGPL Java binding, used unchanged: jni.c finds its classes and members by name.
val openconnectJava = tasks.register<JavaSources>("openconnectJavaSources") {
    dependsOn(prepareOpenconnect)
    packageName = "org.infradead.libopenconnect"
    sources.from(openconnectDir.file("java/src/org/infradead/libopenconnect/LibOpenConnect.java"))
    outputDir = layout.buildDirectory.dir("generated/openconnect/java")
}

android {
    ndkVersion = libs.versions.ndk.get()
    defaultConfig {
        // 64-bit phones and the x86_64 emulator. Add "armeabi-v7a" for 32-bit devices (slower builds).
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        consumerProguardFiles("consumer-rules.pro")
    }
    // libopenconnect + OpenSSL + libxml2; see src/main/cpp/CMakeLists.txt.
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = libs.versions.cmake.get()
        }
    }
}

androidComponents.onVariants { variant ->
    variant.sources.java?.addGeneratedSourceDirectory(openconnectJava, JavaSources::outputDir)
}

tasks.configureEach {
    if (name.startsWith("configureCMake") || name.startsWith("buildCMake")) {
        dependsOn(prepareOpenconnect, prepareLibxml2)
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:secrets"))
    implementation(project(":core:certs"))
    implementation(project(":tunnel:api"))
    implementation(libs.coroutines.android)
}
