# Pathfinder VPN

Multi-protocol Android VPN client (WireGuard, OpenVPN, IKEv2, SSL VPN), MDM-provisioned, GPL-2.0-or-later.
Full design: `app/vpn-app-design.md`. Section 0 lists settled decisions (do not re-ask); section 13 is the phased roadmap. Read only the sections a task needs.

## Status

- Phase 0 (skeleton) done.
- Phase 1 (WireGuard + wizard) done: `tunnel/wireguard` runs wireguard-go on our own tun; wizard imports a `.conf` file or QR code or takes a manual form; Keystore-backed `core/secrets`; Home selection is the default target used by the QS tile and always-on. Tested on an API 34 emulator (consent, connect, disconnect, tile). Not yet tested against a real WireGuard server.
- Phase 2 (provisioning file) done: `*.vpnconf.json` in `Documents/VpnProvisioning`, read with all files access (FileObserver) or a SAF-picked folder (scans); 15 min WorkManager scan plus app start; Import screen with history. Schema and example in `config/format/schema/` (a test keeps them in sync with the parser). Sections for later phases (failover groups, firewall, DNS filter, kill switch, auto-connect, `group:` targets, split tunnel) are parsed and reported as warnings, not applied. Tested on the emulator with all files access; the SAF path is untested on a device.
- Phase 3 (managed configurations) done: `config/managed` reads `RestrictionsManager` live (keys in `app/src/main/res/xml/app_restrictions.xml`, parsed by `PolicyParser`). `provisioning_payload` is desired state: imported as locked MANAGED_CONFIG profiles, replace mode; clearing it removes them. Precedence managed > file > user; USER profiles are never touched. `allow_*` flags gate Home, the wizard, the notification and the tile; `auto_connect_on_boot` uses `BootReceiver`. Tested on the emulator with `tools/testdpc` (live apply, switch/disconnect locks, theme, clear). Not tested: a real MDM (SOTI/Knox may not let admins set the hidden `provisioning_payload` key), boot auto-connect.
- Test DPC: `adb shell dpm set-device-owner com.example.pathfinder_vpn.testdpc/.AdminReceiver` (no accounts on the device), then `adb shell am broadcast -a com.example.pathfinder_vpn.testdpc.SET -n com.example.pathfinder_vpn.testdpc/.SetRestrictionsReceiver --es json <base64 JSON object>`; the object replaces the whole configuration, `{}` clears it.
- Next: Phase 4 (failover, kill switch, split tunneling), design section 13.
- `WgNative` reaches GoBackend's private JNI methods by reflection: re-check their signatures (`javap -p`) whenever the `wireguardTunnel` version changes.
- Disconnect must close the tun (`AppVpnService.shutdown()`): the system stays bound to a VpnService while its tun is open, so `stopService()` alone never destroys it.

## Layout

Only modules with code exist; add the rest (design section 3) when their phase starts.

- `build-logic/` convention plugins: `pathfinder.android.application`, `.android.library`, `.android.library.compose`, `.android.feature` (compose + hilt + common deps), `.hilt`, `.jvm.library` (includes kotlinx.serialization).
- `core/model` (pure JVM), `core/database` (Room + `ProfileRepository`), `core/datastore`, `core/designsystem`, `core/secrets` (`SecretStore`)
- `config/parsers` (pure JVM: `WireGuardConfParser`, `IpLiterals`), `config/format` (pure JVM: `ProvisioningParser`), `config/importer` (`ImportPipeline`), `config/watcher` (`ProvisioningFolder`, `ProvisioningWatcher`), `config/managed` (`PolicyParser`, `ManagedPolicyRepository`, `ManagedPolicyApplier`, `BootReceiver`)
- `tunnel/api` (`TunnelEngine`, `EngineRegistry`, `WireGuardKeys`), `tunnel/orchestrator` (`ConnectionManager`), `tunnel/service` (the one `VpnService` + QS tile), `tunnel/wireguard`
- `feature/home`, `feature/settings`, `feature/wizard`, `feature/importing`, `app`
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
