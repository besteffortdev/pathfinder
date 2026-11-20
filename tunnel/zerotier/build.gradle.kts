plugins {
    id("pathfinder.android.library")
    id("pathfinder.hilt")
}

val thirdParty = layout.projectDirectory.dir("../../third_party")
val zerotierDir = thirdParty.dir("zerotier")

val prepareZerotier = tasks.register<FetchSourceArchive>("prepareZerotier") {
    group = "build setup"
    description = "Downloads and verifies the ZeroTier One sources into third_party/zerotier"
    val v = libs.versions.zerotier.get()
    url = "https://github.com/zerotier/ZeroTierOne/archive/refs/tags/$v.tar.gz"
    sha256 = libs.versions.zerotierSha256
    archive = thirdParty.dir(".downloads").file("ZeroTierOne-$v.tar.gz")
    sourceDir = zerotierDir
    stamp = zerotierDir.file(".prepared-$v")
}

android {
    ndkVersion = libs.versions.ndk.get()
    defaultConfig {
        // The ABIs of the other engines.
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        consumerProguardFiles("consumer-rules.pro")
    }
    // The ZeroTier core and our JNI glue; see src/main/cpp/CMakeLists.txt.
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = libs.versions.cmake.get()
        }
    }
}

tasks.configureEach {
    if (name.startsWith("configureCMake") || name.startsWith("buildCMake")) dependsOn(prepareZerotier)
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":tunnel:api"))
    implementation(libs.coroutines.android)
}
