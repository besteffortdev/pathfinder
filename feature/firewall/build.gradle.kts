plugins {
    id("pathfinder.android.feature")
}

dependencies {
    implementation(project(":config:managed"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
}
