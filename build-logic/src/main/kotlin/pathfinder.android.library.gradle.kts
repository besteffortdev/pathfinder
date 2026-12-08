plugins {
    id("com.android.library")
}

android {
    // :core:database -> com.pathfinder.vpn.core.database
    namespace = ROOT_PACKAGE + path.replace(':', '.')
    compileSdk { version = release(Sdk.COMPILE) { minorApiLevel = Sdk.COMPILE_MINOR } }
    defaultConfig {
        minSdk = Sdk.MIN
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

configureUnitTests()
