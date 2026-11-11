# Pathfinder VPN

Multi-protocol Android VPN client (WireGuard, OpenVPN, IKEv2, SSL VPN), MDM-provisioned, GPL-2.0-or-later.
Full design: `app/vpn-app-design.md`. Section 0 lists settled decisions (do not re-ask); section 13 is the phased roadmap. Read only the sections a task needs.

## Status

- Phase 0 (skeleton) done: modules below, Hilt, Room, DataStore, Compose shell, `AppVpnService` + `FakeEngine`, CI.
- Next: Phase 1 (WireGuard engine + wizard). Delete `tunnel/service/.../fake/` and the "Add demo profile" button then.

## Layout

Only modules with code exist; add the rest (design section 3) when their phase starts.

- `build-logic/` convention plugins: `pathfinder.android.application`, `.android.library`, `.android.library.compose`, `.android.feature` (compose + hilt + common deps), `.hilt`, `.jvm.library` (includes kotlinx.serialization).
- `core/model` (pure JVM), `core/database` (Room + `ProfileRepository`), `core/datastore`, `core/designsystem`
- `tunnel/api` (`TunnelEngine`, `EngineRegistry`), `tunnel/orchestrator` (`ConnectionManager`), `tunnel/service` (the one `VpnService`)
- `feature/home`, `feature/settings`, `app`

## Conventions

- Package root `com.example.pathfinder_vpn`; a library's namespace is derived from its Gradle path (`:core:database` -> `...core.database`). Sources in `src/main/kotlin`.
- New module: a `build.gradle.kts` applying a convention plugin, plus an `include` in `settings.gradle.kts`. Versions only in `gradle/libs.versions.toml`.
- Third-party Gradle plugins cannot be applied by id in module build files (no version on that path); apply them from a convention plugin in `build-logic/`.
- A new protocol = an engine module + one `@Binds @IntoMap @ProtocolKey(...)` binding. Engines depend only on `tunnel/api`, `core/model`, `core/certs`, `core/secrets`.
- Tests: JUnit 5 + coroutines-test, hand-written fakes.
- UI strings are still inline Kotlin literals; move to resources when localisation starts.

## Commands

- Build + unit tests: `./gradlew :core:model:test testDebugUnitTest assembleDebug`
- Lint: `./gradlew lintDebug`
