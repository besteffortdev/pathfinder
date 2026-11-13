// Admin command line for provisioning files: encrypt, decrypt, check, sign. Never shipped in the app.
// Build with ./gradlew :tools:vpnconf:jar, then java -jar tools/vpnconf/build/libs/vpnconf.jar
plugins {
    id("pathfinder.jvm.library")
}

dependencies {
    implementation(project(":config:format"))
}

tasks.named<Jar>("jar") {
    archiveFileName.set("vpnconf.jar")
    manifest { attributes["Main-Class"] = "com.example.pathfinder_vpn.tools.vpnconf.MainKt" }
    // One self-contained jar: the format code, Kotlin and kotlinx.serialization.
    dependsOn(configurations.runtimeClasspath)
    from({ configurations.runtimeClasspath.get().filter { it.name.endsWith(".jar") }.map { zipTree(it) } })
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/versions/9/module-info.class", "module-info.class")
}
