plugins {
    id("pathfinder.android.library.compose")
}

dependencies {
    // Custom Tabs: sign-in pages that the app can close again (BrowserPages.kt).
    implementation(libs.androidx.browser)
}
