# ADR 0007: Separate physical download inventory from index verification

- **Date:** 2026-12-10
- **Status:** Proposed

## Context

A real-device report after ADR 0006 shows about 8.74 GB and 18,898 files in the
selected downloads directory, but 337 verified chapters totaling 5.5 GB in
the application. A refresh took about 25 seconds. The difference is not proof
of deletion or even of complete missing chapters: the index only describes
known identities. A physical inventory must distinguish incomplete folders,
unlinked complete folders, duplicate/conflicting identities and other files.

## Decision

Provide an explicit, read-only storage audit of the known readable-tree and
legacy roots, reporting observed bytes, file counts, availability, and a
category and reason for each chapter candidate or group of other files.
Use actual resolved directory bindings and completion checks; never infer
source ownership from a folder name. Do not follow symbolic links. The audit
does not delete, move or redownload files. Its recovery action runs the
existing metadata recovery with a reopened legacy gate.

Resolve missing ownership using exact chapter IDs from source-qualified
cached chapter lists. Reject conflicting source/series owners. Filter
legacy lookups against observed hash directory names before filesystem
verification. Keep ADR 0006's retained identity and offline integrity rules.

Within a single refresh, share one directory listing, integrity result and
size measurement between index and recovery stages. With a usable nonempty
display snapshot, bypass the separate quick-index pass and reconcile directly. Resolve paths again after metadata
reconciliation and discard evidence at the end of the refresh.

Persist a bounded, versioned display snapshot in the app's cache directory
using AtomicFile, scoped to the configured path and permission state.
Discard it after 24 hours or on malformed data. It contains a previously
verified list, not authoritative chapter identities or integrity evidence.
A single-flight application-scope coordinator shares active requests,
serializes replacement scans and publishes progressive states. Mutation
revisions and storage keys fence stale scan results. Previous snapshots
are labeled and their open/delete actions disabled until verification.
Failed scans cannot replace the persistent display snapshot.

This design adapts the architectural ideas in Mihon's DownloadCache and
DownloadProvider and Aniyomi's AnimeDownloadCache, not their code or
directory-name-only completion assumptions. Yomu keeps its stronger
completion marker and page integrity checks.

## Alternatives

- Trust folder size or file names as proof of downloads: cannot establish
  chapter completeness or ownership.
- Run a full physical audit automatically on every tab entry: expensive
  for large libraries and unnecessary for normal browsing.
- Persist positive integrity checks indefinitely: stale after external
  modification or permission changes.
- Delete or merge unidentified files: risks irreversible data loss.

## Consequences and risks

The audit is an observation, not a filesystem transaction; files may change
during the scan. Missing/inaccessible roots or skipped paths limit totals.
Unknown identities remain for manual review rather than being guessed.
The in-memory refresh cache can reduce duplicate work but does not eliminate
cold scans; the reader and explicit repair still verify independently.
No previous location history, automatic import of ambiguous/unmarked alternate
folders, persistent integrity cache, or new bulk-delete/migration behavior
is introduced. Explicit mutations trigger revision-based reconciliation;
cross-refresh per-file verification reuse remains a separate optimization
requiring evidence and tests. Measure actual recovery and latency on the
reported device before publishing.

## References

- [ADR 0006](0006-retain-download-index-on-partial-scans.md)
- [Download path recovery](../DOWNLOAD_PATH_INDEX_RECOVERY.md)
- `DownloadStorageAudit.kt`, `DownloadIndexScan.kt`, `DownloadIndexBuilder.kt`

### Upstream architectural references

- [Mihon DownloadCache, pinned](https://github.com/mihonapp/mihon/blob/f7f294511bd6ffaf67cd9bd4dec5f643888c8346/app/src/main/java/eu/kanade/tachiyomi/data/download/DownloadCache.kt)
- [Mihon DownloadProvider, pinned](https://github.com/mihonapp/mihon/blob/f7f294511bd6ffaf67cd9bd4dec5f643888c8346/app/src/main/java/eu/kanade/tachiyomi/data/download/DownloadProvider.kt)
- [Aniyomi AnimeDownloadCache, pinned](https://github.com/aniyomiorg/aniyomi/blob/97414446b8a95994c72dd33c41c971a89d4d25b8/app/src/main/java/eu/kanade/tachiyomi/data/download/anime/AnimeDownloadCache.kt)

### Scale regression and safety gates

A synthetic JVM fixture creates 400 chapters with 50 page files each,
checks that the two refresh stages read each page once in the normal case,
and checks a fresh scan and read-only inventory after page removal and
corruption. No wall-clock threshold is asserted on shared CI hardware.
Cancellation is checked between chapter inspections and recovery fences
are checked before committing recovered identities. Storage moves and
activity resume invalidate the presentation generation. A cross-refresh
page-content cache is deliberately not introduced: names, timestamps and
lengths alone do not prove unchanged content.

### Final recovery guardrails

The physical inventory remains available after a failed identity-index read.
It explicitly reports unavailable identity evidence instead of interpreting
a corrupt index as an empty one. A metadata rescan is disabled in that
report until the index can be read. For older unmarked folders, gather
both index and cached-library evidence before applying any proposed
binding. Reject competing source, series or chapter owners, alternative
paths, and suffixes belonging to another owner. Do not replace an existing
marker, and verify chapter integrity before writing a new marker.
