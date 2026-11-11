plugins {
    id("pathfinder.android.feature")
}

dependencies {
    implementation(project(":core:database"))
    implementation(project(":tunnel:orchestrator"))
    implementation(libs.androidx.activity.compose)
}
