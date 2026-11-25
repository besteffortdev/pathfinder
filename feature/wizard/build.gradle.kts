plugins {
    id("pathfinder.android.feature")
}

dependencies {
    implementation(project(":config:managed"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(project(":core:secrets"))
    implementation(project(":core:certs"))
    implementation(project(":config:parsers"))
    implementation(project(":tunnel:api"))
    implementation(project(":tunnel:orchestrator"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.zxing.embedded)
    implementation(libs.tink) // Ed25519 (Proton); the APK gets tink-android
    implementation(libs.jbcrypt) // Proton SRP password hash
}
