plugins {
    id("pathfinder.android.library")
    id("pathfinder.hilt")
}

dependencies {
    api(project(":core:model"))
    api(libs.coroutines.core)
    implementation(libs.datastore.preferences)
}
