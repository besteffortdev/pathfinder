---
name: release
description: Cut a Pathfinder VPN release - bump the version, write the changelog, test, lint, build the signed APK, commit, tag, push (GitLab and GitHub) and publish GitLab and GitHub Releases with the APK. Use when the user says "make a release", "release", "ship it" or gives a version number.
---

# Release

Run every step without asking; the user has authorized pushing releases to GitLab (origin) and GitHub (remote `github`). Keep output short.

1. **Version.** Read `versionName` in `app/build.gradle.kts` and the latest `CHANGELOG.md` entry, and look at `git log v<last>..HEAD` plus the uncommitted diff.
   - New features or managed keys: bump the minor version. Fixes only: bump the patch. Use the user's number if they gave one.
   - Set `versionCode = major*10000 + minor*100 + patch` and `versionName` with one `sed` call.
2. **Changelog.** Add `## X.Y.Z (YYYY-MM-DD)` at the top of `CHANGELOG.md` with `### Added` / `### Fixed` / `### Changed` sections. Write user-facing bullets: what changed and where it appears in the app. Use the style of the earlier entries.
3. **Docs check.** If a screen, the file format or a managed key changed, make sure `docs/`, `README.md` and the CLAUDE.md status lines are updated. Fix only what is missing.
4. **Build.** Run this in one call (PowerShell, timeout 600000):
   ```
   ./gradlew :core:model:test :config:parsers:test :config:format:test testDebugUnitTest lintDebug assembleRelease --console=plain -q 2>&1 | Select-String -Pattern "error|FAIL|e: |Lint found" | Select-Object -First 30
   ```
   No output means it passed. On a failure, stop and report it: don't commit.
5. **Verify the APK.** Run `aapt2 dump badging app/build/outputs/apk/release/app-release.apk | head -1` (from the newest `$LOCALAPPDATA/Android/Sdk/build-tools/*`). The versionCode and versionName must match.
   - Copy the APK to `<scratchpad>/rel/pathfinder-vpn-X.Y.Z.apk` and take its `sha256sum`.
   - Run `apksigner verify --print-certs` on the copy. The signing certificate SHA-256 must be `e4b0f3fa97fdfb1afc9fbef7ab2b39bb7729e127ef5575c20a74418b03e1b403`. Any other value means the wrong key: stop, because it would not install over the old version.
   - The certificate digest is public and goes in the notes. Never print the keystore, its passwords or the properties file.
6. **Commit.** `git add -A`, then check `git status --short` for stray files (build outputs, secrets) and stop if there are any.
   - Commit message: `Release X.Y.Z`, then a body with one short paragraph per change (the why, not a file list), then the Co-Authored-By line from the system reminder.
   - Releases are committed on `main`.
7. **Tag and push.** `git tag -a vX.Y.Z -m "Release X.Y.Z"`, then `git push origin main vX.Y.Z` and `git push github main vX.Y.Z`. If the `github` remote is missing, add it: `git remote add github https://github.com/besteffortdev/pathfinder.git`.
8. **GitLab Release (required: a tag alone is not a release).** Write `<scratchpad>/rel/notes.md` with the Write tool, in this order:
   - `Installs over <previous version> (same signing key); profiles and settings are kept.`
   - this version's CHANGELOG sections;
   - `### Verify the download`, with the APK SHA-256 and the signing certificate SHA-256 in backticks.

   Then run `glab release create vX.Y.Z "<scratchpad>/rel/pathfinder-vpn-X.Y.Z.apk" --name "Pathfinder VPN X.Y.Z" --notes-file "<scratchpad>/rel/notes.md"`. Check with `glab release view vX.Y.Z | grep -A2 ^ASSETS`.

   Then the GitHub Release with the same APK and notes: `gh release create vX.Y.Z "<scratchpad>/rel/pathfinder-vpn-X.Y.Z.apk" -R besteffortdev/pathfinder --title "Pathfinder VPN X.Y.Z" --notes-file "<scratchpad>/rel/notes.md" --verify-tag`. Check with `gh release view vX.Y.Z -R besteffortdev/pathfinder --json assets -q '.assets[].name'`.
9. **Report.** In 3-5 lines: the version, the commit hash, the release URL, and anything not tested on a device.
   - If no device is connected (`$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe devices`), say that the R8 smoke test on the emulator was skipped.
