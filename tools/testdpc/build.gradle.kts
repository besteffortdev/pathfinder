// A minimal device owner for testing managed configurations on an emulator. Never shipped.
plugins {
    id("pathfinder.android.application")
}

android {
    namespace = "com.pathfinder.vpn.testdpc"
    defaultConfig {
        applicationId = "com.pathfinder.vpn.testdpc"
        versionCode = 1
        versionName = "1"
    }
}

dependencies {
    // Only because the application convention enables the Compose compiler.
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.runtime)
}
