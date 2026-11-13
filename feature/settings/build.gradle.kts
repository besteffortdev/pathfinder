plugins {
    id("pathfinder.android.feature")
}

dependencies {
    implementation(project(":config:managed"))
    implementation(project(":core:datastore"))
    implementation(project(":tunnel:orchestrator"))
    implementation(libs.androidx.activity.compose)
}

