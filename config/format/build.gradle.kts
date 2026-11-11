plugins {
    id("pathfinder.jvm.library")
}

dependencies {
    api(project(":core:model"))
    implementation(project(":config:parsers"))
    testImplementation(libs.json.schema.validator)
}
