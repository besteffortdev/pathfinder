plugins {
    id("pathfinder.android.library")
    id("pathfinder.hilt")
}

dependencies {
    api(project(":core:model"))
    api(libs.coroutines.core)
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(project(":config:importer"))
    implementation(project(":config:format"))
    implementation(project(":tunnel:orchestrator"))
    implementation(project(":tunnel:packet"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.coroutines.android)
}
