plugins {
    id("pathfinder.android.library")
    id("pathfinder.hilt")
}

dependencies {
    implementation(project(":config:importer"))
    api(project(":config:managed"))
    implementation(project(":core:datastore"))
    api(project(":core:model"))
    implementation(libs.androidx.documentfile)
    implementation(libs.work.runtime)
    implementation(libs.coroutines.android)
}
