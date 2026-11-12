plugins {
    id("pathfinder.android.library")
    id("pathfinder.hilt")
}

dependencies {
    api(project(":core:model"))
    api(libs.coroutines.core)
    implementation(libs.coroutines.android)
    implementation(libs.work.runtime)
    testImplementation(libs.coroutines.test)
}
