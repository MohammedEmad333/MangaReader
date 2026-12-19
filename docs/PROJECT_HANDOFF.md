# MangaReader / Yomu — Current Project Handoff

**Base repository and release snapshot:** 2026-12-17\
**Download recovery update:** 2026-12-19\
**Repository:** [MohammedEmad333/MangaReader](https://github.com/MohammedEmad333/MangaReader)  
**Connected GitHub account:** `MohammedEmad333`  
**Default branch:** `main`  
**Purpose:** Current operational state and exact continuation steps for a new ChatGPT conversation.

> This is the live handoff. Older session notes under `docs/archive/handoffs/` are historical and may describe obsolete code or release states. Verify this file against GitHub before acting; the repository and current CI are authoritative.

## 1. Project purpose

Yomu (MangaReader) is a native Android manga and anime reader built with Kotlin and Jetpack Compose.

The application supports:
- Manga reading, local downloads, library management, history, backup/restore and storage reconciliation.
- Tachiyomi/Mihon-compatible manga source extensions.
- Aniyomi-compatible anime source extensions and Media3 playback.
- Source browsing/search, migration, reader preferences, and background jobs.

Important repository boundaries:
- `app/`: Android application, UI, reader, downloads, persistence and services.
- `source-api/`: compatibility boundary for external manga/anime extension APKs.
- `.github/workflows/build.yml`: validation, JVM tests, APK packaging, manual signing and optional publishing.
- `docs/ARCHITECTURE.md`: current architecture.
- `docs/adr/`: architectural decisions.
- `docs/DOWNLOAD_PATH_INDEX_RECOVERY.md`: download identity, reviewed recovery workflow, and device verification.

## 2. Verified repository state

| Item | Verified value |
|---|---|
| Repository owner | `MohammedEmad333` |
| Connected account | `MohammedEmad333` |
| Repository permissions | Admin / Maintain / Push |
| Default branch | `main` |
| Main branch protected | Yes (GitHub branch response reported protected) |
| Latest verified main commit | `fbf6f3f1ff9f8f74ebdf01b3ae457cef10ad0a2b` |
| Latest main commit subject | `perf(reader): lease-bounded page cache, safe next-chapter preload, stale-URL recovery (#543)` |
| App version | `0.340` (`versionCode = 340`) |

Useful links:
- [Current main commit](https://github.com/MohammedEmad333/MangaReader/commit/fbf6f3f1ff9f8f74ebdf01b3ae457cef10ad0a2b)
- [Repository Actions](https://github.com/MohammedEmad333/MangaReader/actions)
- [Current architecture](ARCHITECTURE.md)

The handoff branch/PR is documentation-only. Do not edit `main` directly; use a focused branch and PR.

## 3. Recent merged work

| PR | Merge commit | Result |
|---|---|---|
| [#541 — unresolved recovery owner diagnostics](https://github.com/MohammedEmad333/MangaReader/pull/541) | `528ae3b` | Added detailed reasons for unresolved source/series ownership. |
| [#542 — verified Tachiyomi marker URL identity](https://github.com/MohammedEmad333/MangaReader/pull/542) | `9f42f14` | Added strict local parsing of Tachiyomi marker source IDs/URLs and source-qualified Library URL matching. |
| [#543 — reader cache/preload performance](https://github.com/MohammedEmad333/MangaReader/pull/543) | `fbf6f3f` | Added lease-bounded page-cache pruning, guarded next-chapter preload, stale-URL refresh, serialized atomic page transfers and an AVIF decode cap. |

### PR #543 behavior now on main

- Reader page-cache folders are protected by reference-counted leases while in use.
- Background pruning removes unleased folders older than 7 days and applies a 512 MiB budget to unleased data.
- The first prune is deferred 10 seconds after startup; scans are coalesced and rate-limited.
- Next-chapter preload is requested only when the current chapter is complete, the reader is near its end, and a next chapter exists. Tachiyomi preloads the page list and first 3 images.
- Memoized page lists are bounded (15 minutes, 4 entries) and accepted only when complete/usable.
- HTTP 403/410 stale image URLs receive one bounded refresh path.
- Page writes use unique temporary files, validation and atomic publication; same-destination transfers are serialized.
- AVIF decoding is capped at two concurrent decodes.

See [ADR 0015](adr/0015-bounded-reader-page-cache-and-chapter-preload.md). Real-source/device validation of cache pruning, preload hit rate and stale-URL behavior remains a follow-up; the ADR records emulator/fake coverage and the remaining risk.

## 4. Open pull request

**[PR #546 — accept reader cache and preload decision](https://github.com/MohammedEmad333/MangaReader/pull/546)**

- State at last verification: **Open**, not merged.
- Head: `808a978b9dd99309cd1c8be8812ed374efef49a1`.
- Base/main: `fbf6f3f1ff9f8f74ebdf01b3ae457cef10ad0a2b`.
- Change: updates ADR 0015 and its index entry from `Proposed` to `Accepted`.
- PR CI run [#49955354479](https://github.com/MohammedEmad333/MangaReader/actions/runs/49955354479): passed.

Until PR #546 is merged, ADR 0015 remains **Proposed** on `main`. Do not describe it as Accepted before the merge is verified.

## 5. CI and signed preview state

### Latest main push CI

- Run: [#49930884303](https://github.com/MohammedEmad333/MangaReader/actions/runs/49930884303)
- Event: push to `main`.
- Commit: `fbf6f3f1ff9f8f74ebdf01b3ae457cef10ad0a2b`.
- Result: successful.

### Latest manual signed build

- Run: [#49955682454](https://github.com/MohammedEmad333/MangaReader/actions/runs/49955682454)
- Event: `workflow_dispatch` on `main`.
- Commit: `fbf6f3f1ff9f8f74ebdf01b3ae457cef10ad0a2b`.
- App version: **Yomu 0.340**.
- Validation: PASS.
- Unit tests: PASS.
- APK packaging: PASS.
- Required build gate: PASS.
- Signing: PASS.
- Signature verification: PASS.
- Preview `app-preview.apk`: verified **not debuggable**.
- Publishing: **Skipped** (no official release was published by this run).

Signed artifact:
- Name: `signed-apks`.
- Artifact ID: `17072367674`.
- Size: `70,826,859` bytes.
- Expires: **2026-12-24 02:09:59 UTC**.
- ZIP artifact SHA-256 digest: `71015b64264764d472719bbd1461aaeac2b5825415943c2433b3a060cf0c9ee5`.
- APK signer certificate SHA-256: `55c2530072c03e5738d31cb005f60156a9b8170f3457c551abd88c8e0d391701`.
- The signing log verified the preview as not debuggable and checked the signer against the established certificate.

[Download the signed-apks artifact from run #49955682454](https://github.com/MohammedEmad333/MangaReader/actions/runs/49955682454/artifacts/17072367674)

### Official release status

The latest published GitHub release at last verification is the rolling prerelease tag `latest`, named **Yomu v0.339**, published 2026-10-07. Version 0.340 is a signed Preview artifact only; the 2026-12-17 manual run skipped Publishing. Do not call 0.340 an official published release.

- [Latest published release](https://github.com/MohammedEmad333/MangaReader/releases/tag/latest)
- [Release signing procedure](RELEASE_SIGNING.md)

## 6. Reviewed download recovery

The approved December 19, 2026 recovery writes and read-back checks passed:
1 pilot row and 178 batch rows linked, with all 179 approved rows indexed and
complete. The journal matched and the path index was unchanged. A fresh read-only
dry run found 127 unlinked complete folders, none recoverable by exact evidence.
Those ownership gaps are not approved for recovery.

- PR #542 added verified Tachiyomi marker URL evidence for the dry run.
- PR #550 implemented the staged, reviewed writer in [ADR 0017](adr/0017-reviewed-download-index-recovery.md).
- PR #554 added direct access from **More**, before ordinary Downloads refresh.
- [Recovery results and final checks](DOWNLOAD_PATH_INDEX_RECOVERY.md#december-2026-device-verification).

Do not repeat the approved writes. If the device is still in maintenance, follow
the documented restart, read-only check and offline samples before accepting the
verified result. Keep the original reviewed TXT and backups private. Investigate
remaining ownership gaps read-only unless new evidence and a separate approval
justify a write.

## 7. Current architecture and validation rules

- Native Kotlin / Jetpack Compose Android app; `source-api` is an external-extension compatibility boundary.
- Use JDK 17 and the committed Gradle Wrapper. Documented local commands are:
  - `./gradlew testDebugUnitTest`
  - `./gradlew assembleDebug`
  - `./gradlew assemblePreview`
- Pull requests run validation, JVM unit tests, APK packaging and the required `build` gate. PRs do not receive release signing secrets.
- Manual **Build APK** runs on `main` can sign with the persistent key. Tick `release` only when intentionally building a release APK; tick `publish` only with explicit authorization to publish.
- Never add signing keystores, passwords, tokens or other secrets to Git.
- For external source compatibility, compile success is not enough; validate representative manga/anime extensions on a real device for changes affecting source APIs, R8, networking, reader loading or playback.
- Keep changes focused, update the glossary/ADR/docs when a substantial concept or architecture decision changes, and use PRs rather than direct pushes to protected `main`.

## 8. Open work and risks

1. **127 unresolved folders:** do not infer owners from folder names or rewrite the indexes. A fresh dry run is diagnostic only.
2. **Reader cache/preload:** PR #543 is merged; real-device and real-source validation remain a documented risk.
3. **Latest release and Preview:** verify GitHub before relying on the historical artifact and publication details below.

## 9. Handover verification checklist

- Re-fetch `main` and verify the latest SHA, open PRs, and Actions runs.
- Check artifact provenance, expiry, signing and build variant before installing a Preview.
- Use the December 19 recovery results above. Do not rerun Dry Run 6 as a write set.

## 10. Ready-to-copy continuation prompt

> Continue the MohammedEmad333/MangaReader (Yomu) project from `docs/PROJECT_HANDOFF.md`. Verify current `main`, open PRs, Actions and artifact status. The December 19 reviewed recovery linked all 179 approved rows. The follow-up dry run found 127 needing review and none recoverable by exact evidence. Do not repeat the writes or touch the remaining folders without new, independently verified ownership evidence and separate approval. If the device is still in maintenance, follow the final verification steps in `docs/DOWNLOAD_PATH_INDEX_RECOVERY.md`. Use only the connected GitHub account MohammedEmad333 and work through focused branches and PRs.

---

## Historical CI and release snapshot (2026-12-17)

### CI and signed Preview
- Main push build #49930884303 passed.
- Manual Build APK run #49955682454 passed Validation, Unit Tests, APK Packaging, required build gate and Signing. Publishing was skipped.
- Signed artifact: `signed-apks`, ID `17072367674`, 70,826,859 bytes, expiry 2026-12-24 02:09:59 UTC.
- Artifact digest: `71015b64264764d472719bbd1461aaeac2b5825415943c2433b3a060cf0c9ee5`.
- Preview signer SHA-256: `55c2530072c03e5738d31cb005f60156a9b8170f3457c551abd88c8e0d391701`.
- `app-preview.apk` was verified not debuggable.
- Artifact link: https://github.com/MohammedEmad333/MangaReader/actions/runs/49955682454/artifacts/17072367674
- Latest published release remained `Yomu v0.339`; 0.340 is a signed Preview, not a published release.
