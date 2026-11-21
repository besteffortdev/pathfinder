plugins {
    id("pathfinder.jvm.library")
}

dependencies {
    api(project(":core:model"))
    implementation(project(":config:parsers"))
    implementation(libs.tink)
    testImplementation(libs.json.schema.validator)
}
