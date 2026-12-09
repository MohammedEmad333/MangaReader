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

Within a single refresh, share directory verification between index and
recovery stages. Resolve paths again after metadata reconciliation and
discard evidence at the end of the refresh. A previous verified list may
be displayed immediately in the same process, explicitly labeled stale,
with its open/delete actions disabled until current verification. Never
use a display snapshot as permission to read or delete a chapter.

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
is introduced. Measure actual recovery and latency on the reported device
before publishing.

## References

- [ADR 0006](0006-retain-download-index-on-partial-scans.md)
- [Download path recovery](../DOWNLOAD_PATH_INDEX_RECOVERY.md)
- `DownloadStorageAudit.kt`, `DownloadIndexScan.kt`, `DownloadIndexBuilder.kt`
