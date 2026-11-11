plugins {
    id("pathfinder.android.library")
    id("pathfinder.hilt")
}

dependencies {
    api(project(":core:model"))
    api(project(":tunnel:api"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
}
