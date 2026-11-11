plugins {
    id("pathfinder.android.library")
    id("pathfinder.hilt")
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    api(project(":core:model"))
    api(libs.coroutines.core)
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
}
