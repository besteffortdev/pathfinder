plugins {
    id("pathfinder.android.library")
    id("pathfinder.hilt")
}

android {
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        // 64-bit phones and the x86_64 emulator. Add "armeabi-v7a" for 32-bit devices (slower builds).
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    // OpenVPN 2 + OpenSSL from the ics-openvpn submodule; see src/main/cpp/CMakeLists.txt.
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = libs.versions.cmake.get()
        }
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:secrets"))
    implementation(project(":core:certs"))
    implementation(project(":tunnel:api"))
    implementation(libs.coroutines.android)
}
