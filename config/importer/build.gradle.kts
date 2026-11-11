plugins {
    id("pathfinder.android.library")
    id("pathfinder.hilt")
}

dependencies {
    api(project(":config:format"))
    api(project(":core:model"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(project(":core:secrets"))
    implementation(project(":tunnel:api"))
    implementation(project(":tunnel:orchestrator"))
    implementation(libs.coroutines.core)
}
