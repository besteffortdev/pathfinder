plugins {
    id("pathfinder.android.library")
    id("pathfinder.hilt")
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:secrets"))
    // KeyChain client certificates for the relay.
    implementation(project(":core:certs"))
    implementation(project(":tunnel:api"))
    // The connection history (ConnectionRecorder).
    implementation(project(":tunnel:orchestrator"))
    // The WebSocket relay lives in libgojni.so, with the Go engines.
    implementation(project(":tunnel:golib"))
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)
}
