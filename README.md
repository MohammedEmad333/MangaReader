# MangaReader / Yomu

A native Android manga and anime reader built with Kotlin and Jetpack Compose.

Yomu supports local manga reading, downloadable chapters, library management, Tachiyomi/Mihon-style manga extensions, Aniyomi anime extensions, global search, source migration, backups, reading/watch history, configurable reader behavior, and background download/library-refresh jobs.

Anime episodes use the built-in Media3 player with stream selection, subtitles, resume progress, watched state, playback history, retry handling, audio focus, and Android picture-in-picture support. Manga and anime can be filtered independently across Browse, Extensions, Library, History, and global search.

## Project structure

- `app/` — Android application and Compose UI
- `source-api/` — compatibility layer used by supported Tachiyomi/Mihon manga and Aniyomi anime source extensions
- `.github/workflows/build.yml` — CI build, unit tests, APK artifacts, and the rolling `latest` prerelease
- `docs/ARCHITECTURE.md` — current module boundaries, compatibility constraints, and maintenance guidance
- `docs/PROJECT_HANDOFF.md` — current verified project state, open work, CI/artifact status, and continuation instructions
- `docs/RELEASE_SIGNING.md` — secret-backed release signing migration
- `CONTRIBUTING.md` — validation rules and contribution guidance
- `docs/REPOSITORY_MAINTENANCE.md` — PR/CI policy, historical-branch recovery, and branch cleanup
- `docs/archive/designs/` — historical design notes
- `docs/archive/handoffs/` — historical implementation/debugging handoffs

## Requirements

- JDK 17
- Android SDK with API 36 available
- No separate Gradle install: the committed Gradle Wrapper downloads Gradle 8.14.5 and checks its SHA-256
- Android 7.0 / API 24 or newer

## Build

```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug
./gradlew assemblePreview   # non-debuggable build, see docs/adr/0004
```

The debug APK is written to:

```text
app/build/outputs/apk/debug/app-debug.apk
```

## Continuous integration

Pull requests run validation, JVM unit tests and debug/preview APK builds with a read-only token and no secrets. The `build` check aggregates those stages and is required for merging.

Pushes to `main` run the same checks and nothing more: they never sign, publish or move a tag, so merging several pull requests does not produce intermediate releases.

Releases are manual. **Actions → Build APK → Run workflow** on `main` signs the APKs with the persistent release key and verifies their signer; tick **release** to also build the release APK, and tick **publish** to publish them to the rolling `latest` prerelease. Publishing refuses a version that is not newer than the one already published or that has no `docs/releases/v<version>.md`, and moves the `latest` tag to the published commit only as a fast-forward. See [docs/RELEASE_SIGNING.md](docs/RELEASE_SIGNING.md) and [ADR 0003](docs/adr/0003-github-actions-security.md).

## Signing

Signing files are intentionally ignored by Git. Do not add `*.keystore`, `*.jks`, `*.p12`, or `keystore.properties` to the repository.

Local and pull-request builds use the normal Android debug key. Manual workflow runs on `main` reconstruct the persistent release keystore from GitHub Actions secrets and sign every published APK (app and extensions) with it, so installed copies update in place. See [docs/RELEASE_SIGNING.md](docs/RELEASE_SIGNING.md). The release keystore is not tracked in the repository.

## Tests

The project has JVM coverage for several deterministic logic paths, including chapter recognition, download/storage behavior, and series counts. New pure logic should continue to be covered under `app/src/test`, especially reconciliation, backup/restore, migration, indexing, and storage-path behavior.

Run tests with:

```bash
./gradlew testDebugUnitTest
```

## Architecture notes

The large activity/shared-UI refactor has been completed: navigation, state, actions, overlays, reader components, and feature UI now live in focused files. Future refactors should target only files that remain genuinely cohesive-but-large, rather than recreating broad shared containers.

The `source-api` module intentionally carries compatibility dependencies required by external manga and anime source APKs. Dependency upgrades—especially Kotlin, OkHttp, serialization, coroutines, and R8 rules—should be tested against installed Tachiyomi/Mihon and Aniyomi extensions rather than treated as ordinary library bumps.

## Security and permissions

Yomu installs and discovers external source packages, downloads content, and supports user-selected storage locations. This requires permissions that are broader than a typical reader app. Any future Play Store distribution should re-evaluate package visibility, storage, APK install/delete, and cleartext-network requirements against current Play policies.

## Operational security notes

External manga and anime source APKs run with the host application's capabilities. Only install trusted source packages, and review their provenance before installation. The app currently permits cleartext HTTP traffic for compatibility with some sources; it should not be used to transfer credentials or other sensitive data over unencrypted connections. Any move to a restrictive network security policy must be tested against supported extensions.

Broad package visibility and storage permissions are compatibility-related. Review these permissions and replace them with narrower Android APIs where feasible before Play Store distribution.

## Release hygiene

Before publishing a release:

1. Run unit tests.
2. Build and install the debug APK.
3. Verify manga and anime extension loading, browse/search, and series details.
4. Verify manga reader behavior, downloads, library refresh, backup/restore, and downloaded-content behavior.
5. Verify anime stream selection, playback, subtitles, resume/watch state, History, retry behavior, audio focus, and picture-in-picture.
6. Build the signed release only after the debug build has passed the same compatibility checks.
