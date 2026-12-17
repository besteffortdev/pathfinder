import java.util.Properties

plugins {
    id("pathfinder.android.application")
    id("pathfinder.hilt")
}

android {
    namespace = "com.pathfinder.vpn"

    defaultConfig {
        applicationId = "com.pathfinder.vpn"
        // major * 10000 + minor * 100 + patch
        versionCode = 12400
        versionName = "1.24.0"
        // The VPN engines are built for these only; libraries' other ABIs would install but not connect.
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    // Release key from a properties file outside the repo (storeFile, storePassword, keyAlias,
    // keyPassword): -Ppathfinder.signing=<path>, else ~/.android/pathfinder-release.properties.
    // Without it the release APK is built unsigned (CI).
    val signingFile = (findProperty("pathfinder.signing") as String?)?.let(::file)
        ?: file("${System.getProperty("user.home")}/.android/pathfinder-release.properties")
    val releaseSigning = signingFile.takeIf { it.isFile }?.let { f ->
        val p = Properties().apply { f.inputStream().use { load(it) } }
        signingConfigs.create("release") {
            storeFile = file(p.getProperty("storeFile"))
            storePassword = p.getProperty("storePassword")
            keyAlias = p.getProperty("keyAlias")
            keyPassword = p.getProperty("keyPassword")
        }
    }

    // OpenVPN runs as a process (libovpnexec.so), which needs the native libraries extracted to disk.
    packaging {
        jniLibs.useLegacyPackaging = true
    }

    buildFeatures { buildConfig = true }
    buildTypes {
        release {
            releaseSigning?.let { signingConfig = it }
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
        create("enterprise") {
            initWith(getByName("release"))
            applicationIdSuffix = ".enterprise"
            versionNameSuffix = "-enterprise-pilot"
            matchingFallbacks += "release"
        }
    }
}

// config/format uses Tink's JVM artifact (protobuf-java); the APK gets the Android one (protobuf-lite, same API).
configurations.configureEach {
    resolutionStrategy.dependencySubstitution {
        substitute(module("com.google.crypto.tink:tink")).using(module("${libs.tink.android.get().module}:${libs.versions.tink.get()}"))
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:secrets"))
    implementation(project(":tunnel:api"))
    implementation(project(":tunnel:orchestrator"))
    implementation(project(":tunnel:service"))
    implementation(project(":tunnel:ikev2"))
    // The pilot never packages the other engines or the Go relay.
    for (engine in listOf("wireguard", "openvpn", "openconnect", "netbird", "tailscale", "zerotier", "transport")) {
        debugImplementation(project(":tunnel:$engine"))
        releaseImplementation(project(":tunnel:$engine"))
    }
    implementation(project(":core:certs"))
    implementation(project(":feature:home"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:wizard"))
    implementation(project(":feature:importing"))
    implementation(project(":feature:splittunnel"))
    implementation(project(":feature:failover"))
    implementation(project(":feature:firewall"))
    implementation(project(":feature:adblock"))
    implementation(project(":feature:diagnostics"))
    implementation(project(":tunnel:packet"))
    implementation(project(":config:importer"))
    implementation(project(":config:watcher"))
    implementation(project(":config:managed"))
    implementation(project(":widget"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.process)
}
