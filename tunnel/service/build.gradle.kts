plugins {
    id("pathfinder.android.library")
    id("pathfinder.hilt")
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":config:managed"))
    implementation(project(":core:datastore"))
    implementation(project(":tunnel:api"))
    implementation(project(":tunnel:orchestrator"))
    implementation(project(":tunnel:packet"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.coroutines.android)
}
