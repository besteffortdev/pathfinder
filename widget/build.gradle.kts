plugins {
    id("pathfinder.android.library.compose")
    id("pathfinder.hilt")
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(project(":config:managed"))
    implementation(project(":tunnel:orchestrator"))
    implementation(libs.glance.appwidget)
    implementation(libs.glance.material3)
    implementation(libs.coroutines.android)
}
