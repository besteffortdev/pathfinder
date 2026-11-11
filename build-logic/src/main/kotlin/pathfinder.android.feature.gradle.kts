plugins {
    id("pathfinder.android.library.compose")
    id("pathfinder.hilt")
}

dependencies {
    "implementation"(project(":core:model"))
    "implementation"(project(":core:designsystem"))
    "implementation"(catalog.lib("lifecycle-runtime-compose"))
    "implementation"(catalog.lib("lifecycle-viewmodel-compose"))
    "implementation"(catalog.lib("hilt-viewmodel-compose"))
}
