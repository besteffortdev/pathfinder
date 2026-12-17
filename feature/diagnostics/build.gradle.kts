plugins {
    id("pathfinder.android.feature")
}

dependencies {
    implementation(libs.androidx.activity.compose)
    implementation(project(":config:managed"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(project(":core:secrets"))
    implementation(project(":tunnel:orchestrator"))
}

/** Versions of the bundled engines, for the diagnostics summary. */
val engineVersions: String = run {
    fun match(path: String, pattern: String) = rootProject.file(path).takeIf { it.isFile }
        ?.let { Regex(pattern).find(it.readText())?.groupValues?.get(1) } ?: "unknown"
    val openssl = match("third_party/ics-openvpn/main/src/main/cpp/openssl/include/openssl/opensslv.h", "OPENSSL_VERSION_STR \"([^\"]+)\"")
    val openvpn = match("third_party/ics-openvpn/main/src/main/cpp/openvpn/version.m4", """PRODUCT_VERSION_MINOR\], \[(\d+)""")
    val wireguard = match("tunnel/golib/src/main/go/go.mod", """golang.zx2c4.com/wireguard (\S+)""")
    val netbird = match("tunnel/golib/src/main/go/go.mod", """github.com/netbirdio/netbird (\S+)""")
    val tailscale = match("tunnel/golib/src/main/go/go.mod", """tailscale\.com v(\d+\.\d+\.\d+)""")
    listOf(
        "OpenVPN 2.$openvpn", "OpenSSL $openssl", "strongSwan ${libs.versions.strongswan.get()}",
        "OpenConnect ${libs.versions.openconnect.get()}", "libxml2 ${libs.versions.libxml2.get()}",
        "wireguard-go $wireguard", "NetBird $netbird", "Tailscale $tailscale", "Go ${libs.versions.go.get()}",
    ).joinToString()
}

android {
    buildFeatures { buildConfig = true }
    defaultConfig {
        buildConfigField("String", "ENGINE_VERSIONS", "\"$engineVersions\"")
    }
}
