# ADR 0010: Use the download path index as recovery evidence

- **Date:** 2026-12-12
- **Status:** Proposed

## Context

The first read-only recovery report classified all 306 complete unlinked
folders as having unknown chapter markers. The report compared markers only
with `downloads_index.json` and source-qualified chapter caches. It did not
resolve identities from `download_paths.json`, even though that file stores
the chapter ID-to-path map and the source and source-qualified series folder
owners used by `DownloadPaths.recoverIdentity()`.

A zero-match report therefore did not establish that the physical folders
were unrecoverable. The diagnostic omitted an existing independent identity
source.

## Decision

Extend the read-only dry run to parse all three maps from
`download_paths.json` directly, without calling `AtomicFile.openRead()`,
`DownloadPaths.load()`, `rebuild()`, or any recovery writer. A chapter path
is a candidate only when its stored relative path is safe and its source
folder and source-qualified series folder each resolve to exactly one owner
using the same uniqueness rule as `DownloadPaths.recoverIdentity()`.

Combine those candidates with `downloads_index.json` and retained
source-qualified chapter-cache candidates. Report which evidence sources
support each proposed identity. Detect a marker that conflicts with a
different chapter mapped to the same physical folder, duplicate path claims,
unresolved source/series owners, and path mappings that point elsewhere.
When a marker is absent, an exact unique path-index mapping may be reported
as a diagnostic proposal; title-only matches remain lower-confidence.

If the base path-index JSON is unreadable, try its AtomicFile backup by
reading the bytes directly. Never reconcile or rewrite the base/backup during
analysis. A path-index owner conflict blocks a weaker cache-only proposal for
the same chapter ID.

## Alternatives considered

- Continue using only the download index and chapter caches: misses retained
  ownership already present in the path index.
- Call `DownloadPaths.recoverIdentity()`: it calls `load()`, which can scan
  folders and persist a rebuilt index, violating the dry-run read-only
  contract.
- Trust a marker without checking the path index: can accept a copied marker
  or a marker whose path now belongs to another chapter.
- Use folder titles alone: truncation, renames and duplicate names make this
  insufficient evidence.

## Consequences, trade-offs and risks

The dry run can now identify chapters whose current cache or download-index
record is missing, provided the path index still has unique source and series
owners. Damaged or ambiguous owner maps remain unresolved rather than guessed.
A proposed identity is still diagnostic only: the report is a point-in-time
snapshot, not permission to modify files. Any later recovery operation must
re-check page integrity, marker uniqueness, current path ownership and index
revision immediately before writing.

## References

- [ADR 0009](0009-read-only-download-recovery-dry-run.md)
- [Download path recovery](../DOWNLOAD_PATH_INDEX_RECOVERY.md)
- `DownloadRecoveryDryRun.kt`, `DownloadPathRecoveryIdentity.kt`,
  `DownloadPathIndexValidation.kt`