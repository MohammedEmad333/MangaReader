# MangaReader / Yomu — Current Project Handoff

**Base repository and release snapshot:** 2026-12-17\
**Main update:** 2026-12-23\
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
| Verified `main` snapshot (2026-12-23) | `ce84aebbfac9a19ee48f38a49084bd30c34f5871` |
| Commit subject | `perf(library): group category tabs in one pass (#569)` |
| App version on `main` | `0.351` (`versionCode = 351`) |

Useful links:
- [Verified `main` snapshot](https://github.com/MohammedEmad333/MangaReader/commit/ce84aebbfac9a19ee48f38a49084bd30c34f5871)
- [Repository Actions](https://github.com/MohammedEmad333/MangaReader/actions)
- [Current architecture](ARCHITECTURE.md)

The handoff branch/PR is documentation-only. Do not edit `main` directly; use a focused branch and PR.

## 3. Recent merged work

| PR | Merge commit | Result |
|---|---|---|
| [#541 — unresolved recovery owner diagnostics](https://github.com/MohammedEmad333/MangaReader/pull/541) | `528ae3b` | Added detailed reasons for unresolved source/series ownership. |
| [#542 — verified Tachiyomi marker URL identity](https://github.com/MohammedEmad333/MangaReader/pull/542) | `9f42f14` | Added strict local parsing of Tachiyomi marker source IDs/URLs and source-qualified Library URL matching. |
| [#543 — reader cache/preload performance](https://github.com/MohammedEmad333/MangaReader/pull/543) | `fbf6f3f` | Added lease-bounded page-cache pruning, guarded next-chapter preload, stale-URL refresh, serialized atomic page transfers and an AVIF decode cap. |
| [#548: Library first render](https://github.com/MohammedEmad333/MangaReader/pull/548) | `2f8190a` | The Library grid can render before downloaded-chapter verification. The Downloaded filter was removed; optional badges are verified in the background. Same-phone timing was recorded later in #558. See [Performance](PERFORMANCE.md#first-populated-library-grid). |
| [#556: Downloads tab redesign](https://github.com/MohammedEmad333/MangaReader/pull/556) | `cb208d5` | Saved covers or a verified offline first page, filter and sort on one row, labeled unread counts, and delete in the row menu with confirmation. Verified counts, storage usage and progress share one summary; recovery logic is unchanged. |
| [#558: Library preparing indicator](https://github.com/MohammedEmad333/MangaReader/pull/558) | `71cddbf` | Shown only after 450 ms; startup timings are recorded. See [Performance](PERFORMANCE.md). |
| [#559: open saved manga independently](https://github.com/MohammedEmad333/MangaReader/pull/559) | `5057349` | Saved chapters open while the storage scan runs; only the selected chapter is verified first. |
| [#560: incremental Downloads cache](https://github.com/MohammedEmad333/MangaReader/pull/560) | `edf083f` | A finished or deleted chapter updates only its own rows; full checks remain. |
| [#561: Downloads controls](https://github.com/MohammedEmad333/MangaReader/pull/561) | `47b9376` | Compact icon controls, inline search and one warning banner. |
| [#562: opt-in CBZ downloads](https://github.com/MohammedEmad333/MangaReader/pull/562) | `0b20e1e` | Off by default and applies to newly queued chapters. See [Download formats](DOWNLOAD_FORMATS.md). |
| [#563: saved chapter list](https://github.com/MohammedEmad333/MangaReader/pull/563) | `e6cfacd` | Page count, size and progress per chapter; multi-select delete with ownership rechecks. |
| [#564: scheduled auto-download](https://github.com/MohammedEmad333/MangaReader/pull/564) | `8db502f` | Off by default; the first check sets a baseline without downloading the backlog. |
| [#565: Settings search](https://github.com/MohammedEmad333/MangaReader/pull/565) | `4149943` | Finds built-in controls and scrolls to them without changing values. |
| [#566: source migration preview](https://github.com/MohammedEmad333/MangaReader/pull/566) | `55fb1d6` | Copy is the primary action; Move needs separate confirmation. |
| [#567: add-only restore](https://github.com/MohammedEmad333/MangaReader/pull/567) | `5fe5d21` | Previews and adds missing Library data without replacing local data. |
| [#568: on-demand CBZ pages](https://github.com/MohammedEmad333/MangaReader/pull/568) | `579ec8f` | The reader extracts only pages near the viewport. |
| [#569: category tab grouping](https://github.com/MohammedEmad333/MangaReader/pull/569) | `ce84aeb` | Library rows are grouped in one pass. Only a synthetic JVM check was measured. |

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

## 4. Pull request status

No other open pull requests or issues at the December 23 check. [#546](https://github.com/MohammedEmad333/MangaReader/pull/546)
merged and ADR 0015 is Accepted. The rehearsal draft [#553](https://github.com/MohammedEmad333/MangaReader/pull/553)
was closed without merging after the device accepted the recovery. The branch
was retained for future rehearsal.

## 5. CI and signed preview state

Check [Actions](https://github.com/MohammedEmad333/MangaReader/actions) for
current checks. `main` and signed Preview artifacts are not releases. Verify the
[rolling prerelease](https://github.com/MohammedEmad333/MangaReader/releases/tag/latest)
and signing before distributing an APK. The December 17 CI and signing record
is retained in the historical snapshot below.

As of December 23, 2026:

- The `main` build for `ce84aeb` passed ([run 51175052666](https://github.com/MohammedEmad333/MangaReader/actions/runs/51175052666)).
- The latest signed artifact found is from [run 50830914263](https://github.com/MohammedEmad333/MangaReader/actions/runs/50830914263), built from `579ec8f` (0.351 without #569). `signed-apks` expires 2026-12-28 15:20 UTC.
- The rolling prerelease is still `Yomu v0.339`.
- #569 did not change the version, so builds of `579ec8f` and `ce84aeb` both report 0.351.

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

The device restart and offline checks passed on December 19. The reviewed
recovery was accepted and maintenance ended. Do not repeat the approved writes.
Keep the original reviewed TXT and backups private. Investigate the remaining
ownership gaps read-only unless new evidence and a separate approval justify a
write.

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
3. **Library first render:** a same-phone 0.341 Preview check is recorded in [Performance](PERFORMANCE.md#first-populated-library-grid). The #569 grouping change has no on-device measurement.
4. **CBZ benchmark:** both pilot runs on `bench/yomu-cbz-visible-smoke-20261222` failed; the latest completed 0 of 20 samples. There is no timing result to cite.
5. **Latest release and Preview:** verify GitHub before relying on the historical artifact and publication details below.

## 9. Handover verification checklist

- Re-fetch `main` and verify the latest SHA, open PRs, and Actions runs.
- Check artifact provenance, expiry, signing and build variant before installing a Preview.
- Use the December 19 recovery results above. Do not rerun Dry Run 6 as a write set.

## 10. Ready-to-copy continuation prompt

> Continue the MohammedEmad333/MangaReader (Yomu) project from `docs/PROJECT_HANDOFF.md`. Verify current `main`, open PRs, Actions and artifact status. The December 19 reviewed recovery linked all 179 approved rows. The restart and offline checks passed, the result was accepted, and maintenance ended. `main` was last verified at 0.351 (`ce84aeb`, #569) on December 23. The follow-up dry run found 127 folders needing review and none recoverable by exact evidence. Do not repeat the writes or touch the remaining folders without new, independently verified ownership evidence and separate approval. Use only the connected GitHub account MohammedEmad333 and work through focused branches and PRs.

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
