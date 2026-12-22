# Building from source

## Requirements

- JDK 21 (the code targets Java 17).
- Android SDK with **SDK Platform 37.2** (the app compiles against 37.2 and targets 37),
  **NDK 28.2.13676358** and **CMake 3.31.6** (Android Studio → SDK Manager, or
  `android sdk install platforms/android-37.2` with the Android CLI in `cmdline-tools`). The NDK
  and CMake versions are pinned in `gradle/libs.versions.toml`.
- Git, and network access on the first build (sources and the Go toolchain are downloaded).
- Windows, Linux or macOS. On Windows, Windows' 260-character path limit applies to the native
  object files: a checkout like `C:\Users\<you>\AndroidStudioProjects\pathfinder_vpn` works, but
  avoid much deeper paths.

## Get the code

```sh
git clone <repository URL> pathfinder_vpn
cd pathfinder_vpn
# Only the parts of ics-openvpn the OpenVPN 2 build needs (never its AGPL OpenVPN 3 core).
git submodule update --init --depth 1 third_party/ics-openvpn
git -C third_party/ics-openvpn submodule update --init --depth 1 \
  main/src/main/cpp/openvpn main/src/main/cpp/openssl main/src/main/cpp/lz4
```

## Build and test

```sh
./gradlew :core:model:test :config:parsers:test :config:format:test testDebugUnitTest assembleDebug
./gradlew :tunnel:golib:testWsbridge
./gradlew lintDebug
```

The APK is `app/build/outputs/apk/debug/app-debug.apk` (ABIs `arm64-v8a` and `x86_64`).

The first build downloads and verifies (SHA-256 pinned in `libs.versions.toml`) into the
git-ignored `third_party/` folders:

| Gradle task | Fetches / builds |
|---|---|
| `:tunnel:golib:prepareGo`, `generateGoBindings`, `buildGoLibrary` | Go toolchain, the NetBird and Tailscale Java bindings (gobind), then `libgojni.so` (wireguard-go + NetBird + Tailscale) from `tunnel/golib/src/main/go` |
| `:tunnel:ikev2:prepareStrongswan`, `buildStrongswanOpenSsl` | strongSwan 6.1.0 sources, OpenSSL for charon |
| `:tunnel:openconnect:prepareOpenconnect`, `prepareLibxml2` | OpenConnect 9.21 and libxml2 2.15.4 |
| `:tunnel:openvpn` (CMake) | OpenVPN 2 + OpenSSL + LZO + LZ4 from the submodule |

Downloads are cached in `third_party/.downloads/` and Go modules in `third_party/.gocache/`.

## Release build

```sh
./gradlew assembleRelease   # app/build/outputs/apk/release/app-release.apk
```

The release APK is signed when a properties file is found at
`~/.android/pathfinder-release.properties`, or wherever `-Ppathfinder.signing=<path>` points:

```properties
storeFile=C:/Users/<you>/.android/pathfinder-release.jks
storePassword=…
keyAlias=pathfinder
keyPassword=…
```

Without it the build produces `app-release-unsigned.apk`. Keep the keystore and its properties
file out of the repository and backed up. Every update must be signed with the same key, or
devices refuse to install it.

Versioning: `versionName` is `major.minor.patch` and `versionCode` is
`major * 10000 + minor * 100 + patch` (`app/build.gradle.kts`). Add an entry to `CHANGELOG.md`
and tag the commit `vX.Y.Z`.

## Enterprise Pilot

Run `./gradlew :app:assembleEnterprise` to build the separate
`com.pathfinder.vpn.enterprise` application. It inherits release signing and uses
the release variants of the shared libraries. Output is in
`app/build/outputs/apk/enterprise/`. The standard debug and release tasks are unchanged.
See [pilot requirements](enterprise-assurance.md#enterprise-pilot-build) before installation.
Only the pilot's IKEv2 engine is packaged. A separate package allows side-by-side
installation, but Android permits a single active VPN per user.

## Troubleshooting

- **App crashes at launch with "Cannot create an instance of …ViewModel"**: a module's KSP output
  went missing while Gradle thought it was up to date. Re-run it, e.g.
  `./gradlew :feature:home:kspDebugKotlin --rerun`, then rebuild.
- **A source download fails its checksum**: delete the file in `third_party/.downloads/` and build
  again. If it fails again, the upstream archive changed; check the version and hash in
  `libs.versions.toml`.

## Project layout

See `CLAUDE.md` (layout, conventions, per-phase status) and `app/vpn-app-design.md` (full design).
Briefly:

- `core/`: model, Room database, settings, secrets (Keystore), certificates, design system
- `config/`: file parsers, the provisioning format, importer, folder watcher, managed configuration
- `tunnel/`: engine API, connection manager and failover, the `VpnService`, one module per protocol,
  and the packet filter
- `feature/`: one module per screen; `widget/`: Glance widgets; `app/`: the application
- `tools/testdpc`: device-owner test tool (see [Managed configuration](managed-configuration.md#testing-without-an-mdm))
- `tools/vpnconf`: admin command line to encrypt, check and sign provisioning files (`./gradlew :tools:vpnconf:jar`; see [Password protection](provisioning-file.md#password-protection))

## Continuous integration

The repository has no CI pipeline. One would need an Android SDK image with the NDK and CMake
installed, and run the same submodule and Gradle
commands, caching `third_party/.downloads` and `third_party/.gocache`).
