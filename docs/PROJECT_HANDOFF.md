# MangaReader / Yomu — Current Project Handoff

**Last verified:** 2026-12-17  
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
- `docs/DOWNLOAD_PATH_INDEX_RECOVERY.md`: download identity and read-only recovery design.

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

## 6. Download recovery work — current critical thread

The goal is to identify legacy downloaded folders whose chapter markers and path-index ownership became disconnected, without risking the user's downloaded pages.

### Recovery PRs already merged

- PR #539: distinguished missing vs ambiguous source/series owners and listed detailed path-index reasons.
- PR #540: added supplemental missing-owner evidence from persisted `SourceNames` and source-qualified Library entries.
- PR #541: added detailed reasons explaining why supplemental evidence did not resolve an owner.
- PR #542: added verified Tachiyomi marker URL identity as additional local evidence.

Relevant files:
- `app/src/main/java/com/mangareader/app/DownloadRecoveryDryRun.kt`
- `app/src/main/java/com/mangareader/app/DownloadRecoverySupplementalOwners.kt`
- `app/src/main/java/com/mangareader/app/DownloadRecoveryUnresolvedDiagnostics.kt`
- `app/src/main/java/com/mangareader/app/DownloadRecoveryMarkerIdentity.kt`
- `app/src/test/java/com/mangareader/app/DownloadRecoveryMarkerIdentityTest.kt`
- `docs/DOWNLOAD_PATH_INDEX_RECOVERY.md`
- ADRs 0009 and 0011–0014.

### Latest device report received before PR #542

The latest report supplied in this conversation was **Dry Run 5**, generated before the PR #542 marker-URL change was merged. It reported:

| Metric | Result |
|---|---:|
| Complete unlinked folders analyzed | 306 |
| Exact marker matches / proposals | 178 |
| Needs review | 128 |
| Files in the analyzed folders | 8,716 |
| Total size | approximately 2.85 GB |

The 178 were **proposals**, not restored folders. No actual recovery was performed.

The 128 unresolved folders were reported as:
- ManhwaBuddy: 98 — source was identified, but saved Library titles did not match the affected series folder names (the report described 12 Library series for this source).
- HentaiSco: 28 — two affected series-folder names did not match the saved Library titles (the report described 207 Library series).
- SpyFakku: 1 — no matching saved Library title among the report's 2,611 entries.
- HentaiEnvy: 1 — eight possible source IDs matched; source ownership remained ambiguous.

These are Dry Run 5 findings, not a current post-PR-542 measurement. **The URL identity implementation has not yet been validated against a newer device-generated recovery report.**

### What PR #542 added

Tachiyomi chapter markers use the numeric source ID plus chapter URL. The resolver:
- Accepts a missing source owner only when the marker's `tachi:<id>` maps to a persisted `SourceNames` entry that independently matches the stored source folder.
- Rejects malformed numeric-prefixed markers rather than falling back to weaker guessing.
- Compares chapter URLs only with source-qualified Library series IDs for the same numeric source.
- Accepts only a unique exact URL, same resource path under the defined query rule, or strict same-origin path-segment ancestor.
- Rejects ambiguous URL matches; it does not choose the first Library row.
- Performs local parsing only; it makes no network requests.
- Sends candidates through the existing physical-folder, marker uniqueness, duplicate identity and path-conflict checks.

The source code and tests are authoritative for the exact matching behavior. Do not assume every extension uses a series URL that is an ancestor of its chapter URL; unsupported or ambiguous URL layouts must remain unresolved.

### Exact next steps for recovery

1. On the phone, install `app-preview.apk` from the signed 0.340 artifact above, over the existing installation. Do **not** uninstall the app or clear its data.
2. Open **Downloads → Storage audit → Generate recovery dry-run TXT**.
3. Share the new report (call it Dry Run 6 for tracking).
4. Compare it with Dry Run 5: exact proposals, review count, source/series ownership reasons, duplicate markers, conflicts, and any new URL-evidence matches.
5. Review every newly proposed identity before considering a separate recovery writer.
6. Do not perform actual recovery, write markers, rebuild indexes, move/delete pages or re-download content without a separate reviewed plan and explicit user approval.

**Safety invariant:** a dry run is read-only. A proposal is not permission to mutate the user's downloads.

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

1. **PR #546:** review and decide whether to merge the ADR 0015 status change. Its CI passed, but it was still open at last verification.
2. **Dry Run 6:** not yet received after PR #542. This is the immediate recovery task.
3. **128 old unresolved folders:** Dry Run 5 showed source-specific title/URL mismatches and one ambiguous source. Do not guess source-specific URL rules without evidence from the saved IDs and real extension behavior.
4. **Reader cache/preload:** PR #543 is merged; real-device/real-source validation remains a documented risk.
5. **Official release:** latest published version remains 0.339. Version 0.340 is signed Preview only; publishing was skipped.
6. **No actual download recovery has been performed** in this workstream.

## 9. Handover verification checklist

Before continuing in a new conversation:
- Re-fetch `main` and confirm its latest SHA; this handoff records the 2026-12-17 snapshot, not a permanent truth.
- Re-check PR #546 and its CI before deciding whether to merge it.
- Re-check artifact expiry before attempting to download artifact `17072367674`; it expires 2026-12-24 02:09:59 UTC.
- If the artifact expired, run the manual Build APK workflow on current `main` with `release` and `publish` left unchecked, then verify the signer and non-debuggable preview.
- Continue with Dry Run 6 and preserve the read-only invariant.

## 10. Ready-to-copy continuation prompt

> Continue the MohammedEmad333/MangaReader (Yomu) project from `docs/PROJECT_HANDOFF.md`. First verify the current `main` SHA, open PRs and latest GitHub Actions; do not assume the recorded snapshot is still current. PR #542's Tachiyomi marker URL identity change is merged. The last device report (Dry Run 5, before PR #542) had 178 exact proposals and 128 unresolved folders across 306 folders. The signed Yomu 0.340 Preview artifact is run #49955682454, artifact #17072367674, but verify it has not expired. The immediate task is to install the signed Preview and obtain Dry Run 6, then compare the new proposals and unresolved reasons. Keep all download recovery read-only; do not write markers, repair indexes, move/delete pages or re-download anything without a separately reviewed plan and my explicit approval. PR #546 is open to mark ADR 0015 Accepted; inspect its current status before deciding what to do. Use only the connected GitHub account MohammedEmad333 and work through focused branches and PRs.


---

## Verified continuation update — 2026-12-17

**Latest verified main:** `fbf6f3f1ff9f8f74ebdf01b3ae457cef10ad0a2b`  
**Latest merged feature:** PR #543 (reader cache/preload performance).  
**Current app version:** 0.340.

### CI and signed Preview
- Main push build #49930884303 passed.
- Manual Build APK run #49955682454 passed Validation, Unit Tests, APK Packaging, required build gate and Signing. Publishing was skipped.
- Signed artifact: `signed-apks`, ID `17072367674`, 70,826,859 bytes, expiry 2026-12-24 02:09:59 UTC.
- Artifact digest: `71015b64264764d472719bbd1461aaeac2b5825415943c2433b3a060cf0c9ee5`.
- Preview signer SHA-256: `55c2530072c03e5738d31cb005f60156a9b8170f3457c551abd88c8e0d391701`.
- `app-preview.apk` was verified not debuggable.
- Artifact link: https://github.com/MohammedEmad333/MangaReader/actions/runs/49955682454/artifacts/17072367674
- Latest published release remained `Yomu v0.339`; 0.340 is a signed Preview, not a published release.

### Open PR #546
- https://github.com/MohammedEmad333/MangaReader/pull/546
- Documentation-only: marks ADR 0015 and its index entry Accepted after PR #543 merged the implementation.
- Head: `808a978b9dd99309cd1c8be8812ed374efef49a1`.
- CI #49955354479 passed.
- Still open/unmerged at last verification. Re-check before action.

### Download recovery state
- PRs #539–#542 are merged; PR #542 introduced strict Tachiyomi marker source/URL identity evidence.
- Latest device report received before PR #542 was Dry Run 5: 306 complete unlinked folders, 178 exact-marker proposals (58.2%), 128 needing review, 8,716 files, about 2.85 GB.
- Dry Run 5 unresolved distribution: ManhwaBuddy 98, HentaiSco 28, SpyFakku 1, HentaiEnvy 1 (eight possible source IDs).
- The 178 are proposals, not recovered folders. No actual recovery was performed.
- **Dry Run 6 has not yet been received.** Install the signed 0.340 Preview over the existing app without clearing data, then run Downloads → Storage audit → Generate recovery dry-run TXT.
- Preserve READ ONLY: no index writes, marker writes, moves, deletes or redownloads without a separately reviewed plan and explicit approval.

### Immediate next steps
1. Re-check current main SHA, PRs and workflows.
2. Review/merge PR #546 only after confirming the ADR 0015 status change is accurate and CI/review policy is satisfied.
3. Verify the signed artifact has not expired; otherwise create a new manual Build APK on main with release/publish unchecked.
4. Obtain Dry Run 6 and compare folder-by-folder proposals and unresolved reasons with Dry Run 5.
5. Keep recovery read-only until every proposed identity and page-integrity condition is independently reviewed.

### Ready-to-copy continuation prompt
> Continue Yomu/MangaReader from `docs/PROJECT_HANDOFF.md`. First re-check the current main SHA, open PRs and GitHub Actions; the handoff is a snapshot. PR #542's Tachiyomi marker URL evidence is merged. The latest received device report (Dry Run 5, before PR #542) had 178 exact proposals and 128 review folders out of 306. Signed Yomu 0.340 Preview is run #49955682454, artifact #17072367674; verify expiry before using it. Get a fresh Dry Run 6 after installing Preview, compare it with Dry Run 5, and keep recovery READ ONLY. PR #546 is an open documentation-only change to accept ADR 0015; inspect it before deciding. Use only connected GitHub account MohammedEmad333 and focused PRs. Do not modify download files, markers or indexes without a separate reviewed plan and my explicit approval.
