# Pathfinder VPN

Multi-protocol Android VPN client (WireGuard, OpenVPN, IKEv2, SSL VPN), MDM-provisioned, GPL-2.0-or-later.
Full design: `app/vpn-app-design.md`. Section 0 lists settled decisions (do not re-ask); section 13 is the phased roadmap. Read only the sections a task needs.

## Status

- Phase 0 (skeleton) done.
- Phase 1 (WireGuard + wizard) done: `tunnel/wireguard` runs wireguard-go on our own tun; wizard imports a `.conf` file or QR code or takes a manual form; Keystore-backed `core/secrets`; Home selection is the default target used by the QS tile and always-on. Tested on an API 34 emulator (consent, connect, disconnect, tile). Not yet tested against a real WireGuard server.
- Phase 2 (provisioning file) done: `*.vpnconf.json` in `Documents/VpnProvisioning`, read with all files access (FileObserver) or a SAF-picked folder (scans); 15 min WorkManager scan plus app start; Import screen with history. Schema and example in `config/format/schema/` (a test keeps them in sync with the parser). Sections for later phases (failover groups, firewall, DNS filter, kill switch, auto-connect, `group:` targets, split tunnel) are parsed and reported as warnings, not applied. Tested on the emulator with all files access; the SAF path is untested on a device.
- Phase 3 (managed configurations) done: `config/managed` reads `RestrictionsManager` live (keys in `app/src/main/res/xml/app_restrictions.xml`, parsed by `PolicyParser`). `provisioning_payload` is desired state: imported as locked MANAGED_CONFIG profiles, replace mode; clearing it removes them. Precedence managed > file > user; USER profiles are never touched. `allow_*` flags gate Home, the wizard, the notification and the tile; `auto_connect_on_boot` uses `BootReceiver`. Tested on the emulator with `tools/testdpc` (live apply, switch/disconnect locks, theme, clear). Not tested: a real MDM (SOTI/Knox may not let admins set the hidden `provisioning_payload` key), boot auto-connect.
- Test DPC: `adb shell dpm set-device-owner com.example.pathfinder_vpn.testdpc/.AdminReceiver` (no accounts on the device), then `adb shell am broadcast -a com.example.pathfinder_vpn.testdpc.SET -n com.example.pathfinder_vpn.testdpc/.SetRestrictionsReceiver --es json <base64 JSON object>`; the object replaces the whole configuration, `{}` clears it.
- Phase 4 (failover, kill switch, split tunneling) done. `FailoverController` (pure, tested with virtual time) runs every session: a single profile is a group of one that stops after a failed first round but retries forever once it has connected. `HealthMonitor`: WireGuard handshake age (nudged with a UDP packet when idle), HTTP or DNS probe; no network = wait, not fail over. Kill switch: before each attempt the service swaps in a blocking tun (routes everything, excludes only this app so engines reach their servers); without it the tun is released. Split tunnel merged in `TunConfig.merge` (engine, then profile, then managed policy); the service uses `excludeRoute` on API 33+, `RouteCalculator` complements below. Groups: `failover_groups` table (members as an ordered JSON list), from files, the managed payload or the group editor. Lockdown/always-on are only known while the service runs (`SystemVpnStatus`). Tested on the emulator: group failover with timeouts, kill switch blocking (ping fails) and stay-blocked, excluded routes as throw routes, per-app exclusion by uid. Not tested: a real WireGuard server (successful handshake, runtime loss, fail-back), Android 11/12 route complement on a device.
- Default connect target is stored as `profile:<id>` / `group:<id>` (`ConnectTarget.key`) under the old `default_profile` key; bare ids still read as profiles.
- Phase 5 (OpenVPN) done. `OvpnParser` (config/parsers) splits secret inline blocks into `keyMaterialRef`, rejects TAP/file references/server configs, drops scripts and management lines. `tunnel/openvpn`: `OpenVpnEngine` runs `libovpnexec.so --config stdin` from `nativeLibraryDir` (app uses `useLegacyPackaging`) and drives it over a unix-socket management interface (`ManagementSession`, pure, unit-tested): tun and PROTECTFD via fd passing, credentials, KeyChain signing (`management-external-key nopadding pkcs1`). `core/certs`: `CertStore`, `chooseAlias`. Wizard `.ovpn` import; Home "Sign-in details" and "Certificate"; imports keep credentials the user entered. OpenVPN's stdout goes to logcat tag `OpenVPN`. Tested on the emulator: binary runs (OpenVPN 2.7, OpenSSL 4.1), management handshake, credentials, protect, timeout + SIGTERM stop, kill switch, option errors shown in the UI. Not tested: a real OpenVPN server (OPENTUN/routes/DNS, reconnects), KeyChain signing (TLS 1.3 PSS relies on OpenVPN padding for `nopadding`), armeabi-v7a (not built).
- Native build: `tunnel/openvpn/src/main/cpp/CMakeLists.txt` builds OpenVPN 2 + OpenSSL + LZO + LZ4 (static) into one executable from the `third_party/ics-openvpn` submodule, reusing its `.cmake` helpers and reading its `openvpn_srcs` list. Never use ics-openvpn's own CMakeLists: it builds OpenVPN 3 (AGPL, incompatible with GPLv2-only). Fetch only the needed nested submodules: `git -C third_party/ics-openvpn submodule update --init --depth 1 main/src/main/cpp/openvpn main/src/main/cpp/openssl main/src/main/cpp/lz4`. NDK/CMake versions in `libs.versions.toml`. Licenses in `THIRD_PARTY_NOTICES.md`.
- Next: Phase 6 (IPsec/IKEv2), design section 13.
- `WgNative` reaches GoBackend's private JNI methods by reflection: re-check their signatures (`javap -p`) whenever the `wireguardTunnel` version changes.
- Disconnect must close the tun (`AppVpnService.shutdown()`): the system stays bound to a VpnService while its tun is open, so `stopService()` alone never destroys it.

## Layout

Only modules with code exist; add the rest (design section 3) when their phase starts.

- `build-logic/` convention plugins: `pathfinder.android.application`, `.android.library`, `.android.library.compose`, `.android.feature` (compose + hilt + common deps), `.hilt`, `.jvm.library` (includes kotlinx.serialization).
- `core/model` (pure JVM), `core/database` (Room + `ProfileRepository`), `core/datastore`, `core/designsystem`, `core/secrets` (`SecretStore`), `core/certs` (KeyChain)
- `config/parsers` (pure JVM: `WireGuardConfParser`, `OvpnParser`, `IpLiterals`), `config/format` (pure JVM: `ProvisioningParser`), `config/importer` (`ImportPipeline`), `config/watcher` (`ProvisioningFolder`, `ProvisioningWatcher`), `config/managed` (`PolicyParser`, `ManagedPolicyRepository`, `ManagedPolicyApplier`, `BootReceiver`)
- `tunnel/api` (`TunnelEngine`, `EngineRegistry`, `WireGuardKeys`, `RouteCalculator`), `tunnel/orchestrator` (`ConnectionManager`, `FailoverController`, `HealthMonitor`), `tunnel/service` (the one `VpnService` + QS tile), `tunnel/wireguard`, `tunnel/openvpn` (engine + native build)
- `feature/home`, `feature/settings`, `feature/wizard`, `feature/importing`, `feature/splittunnel`, `feature/failover` (group editor), `app`
- `tools/testdpc`: a minimal device owner for testing managed configurations; never shipped.

## Conventions

- Package root `com.example.pathfinder_vpn`; a library's namespace is derived from its Gradle path (`:core:database` -> `...core.database`). Sources in `src/main/kotlin`.
- New module: a `build.gradle.kts` applying a convention plugin, plus an `include` in `settings.gradle.kts`. Versions only in `gradle/libs.versions.toml`.
- Third-party Gradle plugins cannot be applied by id in module build files (no version on that path); apply them from a convention plugin in `build-logic/`.
- A new protocol = an engine module + one `@Binds @IntoMap @ProtocolKey(...)` binding. Engines depend only on `tunnel/api`, `core/model`, `core/certs`, `core/secrets`.
- Tests: JUnit 5 + coroutines-test, hand-written fakes.
- UI strings are still inline Kotlin literals; move to resources when localisation starts.

## Commands

- Build + unit tests: `./gradlew :core:model:test :config:parsers:test :config:format:test testDebugUnitTest assembleDebug` (pure JVM modules need their own `:test`; add new ones here and in `.github/workflows/ci.yml`)
- Lint: `./gradlew lintDebug`
