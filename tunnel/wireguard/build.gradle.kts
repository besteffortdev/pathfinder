plugins {
    id("pathfinder.android.library")
    id("pathfinder.hilt")
}

android {
    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:secrets"))
    implementation(project(":tunnel:api"))
    // wireguard-go lives in libgojni.so, with the other Go engines.
    implementation(project(":tunnel:golib"))
    implementation(libs.coroutines.android)
}
