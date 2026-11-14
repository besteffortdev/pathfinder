plugins {
    id("pathfinder.android.library")
    id("pathfinder.hilt")
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:secrets"))
    implementation(project(":tunnel:api"))
    // NetBird's Android client lives in libgojni.so, with the other Go engines.
    implementation(project(":tunnel:golib"))
    implementation(libs.coroutines.android)
}
