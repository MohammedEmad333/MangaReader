# Download path index resilience

The readable download tree (`Source/Series/Chapter`) is backed by
`download_paths.json`. The index now uses Android `AtomicFile` for crash-safe
writes and backup-aware reads, including legacy JSON without format changes.

When a previously saved index cannot be parsed, the app attempts to
reconstruct chapter paths from the existing per-chapter `.chapterid` markers.
Malformed paths, traversal segments, absolute paths, and entries with invalid
folder names are ignored rather than used for filesystem access.

This does not delete downloaded pages or modify the configured storage root.
Older downloads with intact index data retain the same relative paths.

## Verification

Unit tests cover valid Unicode paths, directory traversal, absolute paths,
invalid segments, and malformed folder names. Device verification is still
required for interrupted writes, SAF/external storage, and metadata recovery
for old folders whose marker files are missing.

## Partial storage access and retained identity

The verified offline view and persisted identity index are different things.
Recovery adds newly found records to the latest persisted index without
removing temporarily unreadable records. An invalid index read prevents a
write rather than silently replacing the original data. Chapter marker scans consider the active, selected and app-internal roots
together and reject conflicting relative paths. Known mapped folders
are checked in those roots; a non-active
readable-tree folder needs a matching `.chapterid`. Copies are not merged.
The Downloads view labels partial totals and retained, unverified records.
See [ADR 0006](adr/0006-retain-download-index-on-partial-scans.md).

Retry reopens legacy recovery; returning to the activity also rechecks
storage access. This does not scan arbitrary old locations, infer unknown
identities from unmarked alternate-root folder names, or change
bulk-delete or configured-location migration policy. Reorganising old
hash directories now skips occupied destinations and never migrates
already-filed readable-tree chapters solely because the active root changed.
Cross-volume reorganisation verifies a staged copy before removing its source.
Verify on a real device with external storage becoming unavailable and returning.

## Physical storage inventory and performance

From Downloads, select **Storage audit** after the current scan completes.
Compare observed total bytes with indexed-and-complete bytes. The report
lists observed totals per root and all candidate folders and other files by category, path,
file count, size and reason. Unreadable or absent roots and skipped paths
mean that totals can be partial. It is a local snapshot, not a deletion
or download plan. **Rescan identities** reopens metadata recovery without
queueing network downloads. Exact cached chapter IDs are considered when
the chapter marker is known but ownership is missing; conflicting cached
owners are not guessed. Legacy hash lookups are restricted to observed names.

Normal refreshes reuse verification and size measurements within a single
scan. The coordinator shares an active refresh and fences obsolete results
when downloads or the selected storage change. A disposable, atomic
display snapshot can be restored from cacheDir after a restart, subject to
the storage key and 24-hour expiry. Stale entries are explicitly labeled
and cannot authorize opening or deleting chapters. Explicit integrity
verification remains independent. See
[ADR 0007](adr/0007-download-storage-inventory.md). Test with a large real
library, permission changes, duplicate folders, and missing identities.

The refresh-local inspection uses a shared listing for integrity and byte
accounting. A nonempty persisted display snapshot skips the separate initial
index pass while reconciliation runs. A new refresh checks chapter contents
again; no page-header result is persisted across refreshes. The
`LargeDownloadIndexScanTest` fixture exercises 20,000 small synthetic page
files and checks operation counts, missing/invalid pages and inventory totals.
Its CI runtime is not a prediction of Android external-storage latency.

An unreadable identity index no longer prevents a physical storage audit;
its ownership summary is explicitly unavailable, and no recovery write
is offered from that report. Unmarked legacy recovery gathers competing
metadata candidates before binding a folder; an ambiguous owner, a
conflicting path, an incompatible owner-derived suffix, or an existing
marker blocks automatic reassignment.

## Foreground refresh and independent audit

Returning from another app does not itself invalidate the index. Active
requests with the same storage/permission/availability and mutation key
are reattached; successful completed UI results may be reused for five
minutes. The foreground tab polls once a minute and explicit refresh still
invalidates the generation. This revises the former unconditional resume
invalidation in [ADR 0007](adr/0007-download-storage-inventory.md);
see [ADR 0008](adr/0008-lifecycle-aware-download-index-refresh.md).
A fresh indexed list is emitted before older-folder reconciliation and
stage-local progress is displayed. Storage audit is independently available
during indexing; when the last published path map or storage resolution
is unavailable it reports physical totals without claiming index ownership.
Neither cache freshness nor audit replaces independent file validation.

The audit dialog's **Copy full report** action copies the complete line-oriented
summary, all roots and every classified folder path/detail to the Android
clipboard. It exports the full in-memory audit rather than only the currently
visible scroll viewport; no filesystem changes are performed.

## Read-only recovery dry run

From the storage audit, **Generate recovery dry-run TXT** analyzes every
complete unlinked folder against `downloads_index.json`, the three maps in
`download_paths.json`, and retained source-qualified chapter lists. The path
index is parsed directly from its JSON bytes (including a read-only fallback
to its `.bak` file); the dry run does not call `DownloadPaths.load()`,
`recoverIdentity()`, `rebuild()` or `AtomicFile.openRead()`. A path-index
candidate is accepted only when its chapter path is safe and both source and
source-qualified series folder owners are unique. The report labels evidence
sources and detects marker/path-index conflicts, unresolved owners, duplicate
markers, multiple folders for one candidate, existing path conflicts, partial
series matches and folders without metadata.

The report is written only to the app's private cache directory and shared
through FileProvider. Reading source JSON for this operation avoids
AtomicFile.openRead() so a backup file is not reconciled as a side effect.
The analysis does not call recovery writers, create chapter markers, alter
either download index, move/delete pages, or download anything. A match is
only a proposal; any later recovery must re-check current page integrity and
identity immediately before applying it. See [ADR 0009](adr/0009-read-only-download-recovery-dry-run.md).


## Path-index owner diagnostics

The recovery dry-run report distinguishes why a chapter path cannot be resolved:
- invalid or unsafe chapter path;
- no source mapping owns the stored source folder;
- multiple source mappings claim the stored source folder;
- no source-qualified series mapping exists under the uniquely resolved source;
- multiple source-qualified series mappings claim the stored series folder.

Each unresolved chapter includes its reason and relevant folder/owner IDs. The
summary counts each reason across the complete path-index snapshot, including
unlinked folders whose marker points to that chapter. These are diagnostic
categories only: they do not select an owner, alter index data, write markers,
or make a folder recoverable. The report remains read-only.


## Supplemental owner evidence

When a chapter path has a missing source or source-qualified series owner, the
read-only dry run may build a supplemental candidate from independent local
metadata. Chapter IDs are source-local and do not encode a reliable source ID.
For a missing source owner, exactly one persisted `SourceNames` entry must
match the stored source folder using the download naming policy. For a missing
series owner, the path index must already have resolved exactly one source.
In either case, exactly one Library entry for that source must match the stored
series folder. Invalid paths, ambiguous owners, conflicting mappings, missing
metadata, and multiple matches remain unresolved.

Supplemental candidates are proposals only. They do not repair the path index,
write chapter markers, or move pages. The ordinary dry-run matcher must still
match the marker and physical folder path, and any later recovery must repeat
page-integrity, marker-uniqueness, path, and index-revision checks immediately
before writing. See [ADR 0012](adr/0012-supplemental-download-path-owners.md).


## Supplemental unresolved-owner reasons

For each chapter path whose source or source-qualified series owner is missing,
the dry-run report now explains why supplemental local evidence did not produce
a candidate. Reasons distinguish absent persisted source names, source-name
mismatches and collisions, source IDs already mapped elsewhere, sources with
no saved Library series, unmatched or ambiguous Library titles, and series IDs
already mapped to a different folder. The report includes the relevant source
and series folders and any matching IDs.

These are explanations of the current persisted snapshot, not repair
instructions. No source/series owner is selected from an ambiguous result and
no index, marker or download folder is modified. The dry run remains read-only.
See [ADR 0013](adr/0013-explain-unresolved-supplemental-owners.md).


## Tachiyomi marker URL identity

Tachiyomi chapter markers are produced by the adapter as
`<numeric-source-id>:<chapter-url>`. The read-only supplemental resolver may
use that prefix only when the corresponding persisted `SourceNames` entry
matches the stored source folder under the existing owner-derived naming
policy. A numeric-looking but malformed or unsupported URL never falls back
to weaker source-name guessing.

For a missing series owner, the resolver compares the chapter URL with
source-qualified Library series IDs that use the same numeric Tachiyomi source
ID. It accepts only a unique exact URL, same resource path under the defined
query rule, or strict path-segment ancestor relationship on the same origin.
It rejects different origins, path-prefix collisions, dot-segment paths,
fragments, credentials, unsupported schemes and ambiguous matches. This is a
local string/URI comparison; it performs no network request.

URL identity is additional evidence, not a recovery action. Candidates still
pass the ordinary marker, physical-folder, duplicate and path-conflict checks.
The dry run does not change indexes, markers or download files. See
[ADR 0014](adr/0014-use-verified-tachiyomi-marker-urls.md).

## Applying separately reviewed exact-marker rows

Open **More > Reviewed download recovery** directly. Do not open the ordinary
Downloads tab to reach this tool. Maintenance holds ordinary reconciliation
before the fresh dry run and report import. Save the new TXT locally and use
it to recheck the separately approved rows. **Choose original dry-run TXT**
imports the original local report by its reviewed SHA-256; a fresh diagnostic
report is not approval. Do not attach a private report to GitHub.

First create and verify a fresh password-protected settings backup. Plug in the
phone and leave its selected storage mounted. An empty, idle queue is safe;
otherwise pause it and wait until it is idle. Run the read-only preflight and
keep the separate verified encrypted export of both indexes. Review the
one-row preview before requesting separate approval for the pilot write. After
the write, use the in-tool read-back and offline page preview, without opening
the ordinary Downloads tab or the regular reader. The remaining rows require
a separate approval. Check the final result again after restarting, before
allowing normal refresh.

The writer changes only `downloads_index.json` and makes private recovery
journals and backup copies. It never calls **Rescan identities**. Keep the
journal and backup on any failure; compare the recorded checksums rather than
resetting the live index. See [ADR 0017](adr/0017-reviewed-download-index-recovery.md).

### December 2026 device verification

The isolated synthetic rehearsal passed in CI and on a phone on December 19.
The production recovery then used Yomu 0.341 Preview and the separately reviewed
original Dry Run 6 TXT. The pilot (report row 129) linked one chapter and its
saved page opened offline. The separately approved batch linked the remaining
178 rows: 0 already linked, 0 skipped, and 0 failed. Read-back found 179 of 179
approved rows indexed and complete. The recovery journal matched the live index,
and the path index was unchanged.

A fresh, read-only dry run after the writes found 127 complete unlinked folders:
0 potentially recoverable by exact evidence and 127 needing review. These folders
were outside the approved write set and remain untouched. Leave them alone unless
new, independently verified ownership evidence supports a separate reviewed plan.
The follow-up TXT confirms the result; it is not a substitute for the original
approved TXT and SHA-256 in the recovery tool.

On December 19, the restart and offline checks passed, the reviewed recovery was
accepted, and maintenance ended. The isolated rehearsal [PR #553](https://github.com/MohammedEmad333/MangaReader/pull/553)
was closed without merging. Do not rerun the approved writes. The remaining 127
folders still require new ownership evidence and separate approval before any
write.

### Final verification before resuming ordinary refresh

Restart Yomu and return directly to **More > Reviewed download recovery**.
Reimport the original approved TXT and SHA-256, then run **Check current files
and recovery journal (read only)**. Verify that all approved rows are indexed
and complete, the journal matches, and the path index is unchanged. Use **Open
offline** to check every source sample the tool offers. Only after those checks
pass, confirm the restart and recheck in the dialog and choose **Accept verified
recovery and end maintenance**. Wait for verification before closing the dialog.
If any check fails, leave maintenance in place and retain the journal and backups.
