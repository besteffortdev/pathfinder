plugins {
    id("pathfinder.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    buildFeatures { compose = true }
}

dependencies {
    "implementation"(platform(catalog.lib("compose-bom")))
    "implementation"(catalog.lib("compose-material3"))
    "implementation"(catalog.lib("compose-ui-tooling-preview"))
    "debugImplementation"(catalog.lib("compose-ui-tooling"))
}
