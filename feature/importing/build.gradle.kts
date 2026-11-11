plugins {
    id("pathfinder.android.feature")
}

dependencies {
    implementation(project(":config:importer"))
    implementation(project(":config:watcher"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(libs.androidx.activity.compose)
}
