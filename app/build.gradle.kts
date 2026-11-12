plugins {
    id("pathfinder.android.application")
    id("pathfinder.hilt")
}

android {
    namespace = "com.example.pathfinder_vpn"

    defaultConfig {
        applicationId = "com.example.pathfinder_vpn"
        versionCode = 1
        versionName = "0.1.0"
    }

    // OpenVPN runs as a process (libovpnexec.so), which needs the native libraries extracted to disk.
    packaging {
        jniLibs.useLegacyPackaging = true
    }

    buildTypes {
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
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
    implementation(project(":tunnel:wireguard"))
    implementation(project(":tunnel:openvpn"))
    implementation(project(":tunnel:ikev2"))
    implementation(project(":tunnel:openconnect"))
    implementation(project(":core:certs"))
    implementation(project(":feature:home"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:wizard"))
    implementation(project(":feature:importing"))
    implementation(project(":feature:splittunnel"))
    implementation(project(":feature:failover"))
    implementation(project(":feature:firewall"))
    implementation(project(":feature:adblock"))
    implementation(project(":tunnel:packet"))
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
