plugins {
    id("pathfinder.android.library")
    id("pathfinder.hilt")
}

dependencies {
    implementation(project(":config:importer"))
    implementation(project(":core:datastore"))
    api(project(":core:model"))
    implementation(libs.androidx.documentfile)
    implementation(libs.work.runtime)
    implementation(libs.coroutines.android)
}
