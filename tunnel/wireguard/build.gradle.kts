plugins {
    id("pathfinder.android.library")
    id("pathfinder.hilt")
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:secrets"))
    implementation(project(":tunnel:api"))
    implementation(libs.wireguard.tunnel)
    implementation(libs.coroutines.android)
}
