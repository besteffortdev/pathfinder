plugins {
    id("pathfinder.android.feature")
}

dependencies {
    implementation(project(":config:managed"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(project(":core:secrets"))
    implementation(project(":core:certs"))
    implementation(project(":tunnel:orchestrator"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.vico.compose.m3)
}
