# ADR 0009: Analyze unlinked downloads before applying recovery

- **Date:** 2026-12-12
- **Status:** Accepted

## Context

The device storage audit found 306 complete chapter-shaped folders (about
2.85 GB) without a verified index binding. Existing automatic recovery is
intentionally conservative and may decline a folder when source, series or
chapter names have changed, metadata is missing, or more than one owner is
possible. Applying guesses directly would risk attaching the wrong chapter
to a folder of valid pages.

## Decision

Add an explicit read-only dry-run report for every complete unlinked folder.
Build candidates from the durable download index and source-qualified cached
chapter lists. Use the same sanitization and owner-derived suffix rules as
DownloadPathNaming. Prefer an exact, unique chapter ID marker. When no marker
exists, require a unique source/series/chapter path match. Detect duplicate
markers, multiple folders for one identity, existing path-map conflicts,
partial source/series matches, unknown IDs and unsupported layouts.

Read the JSON files directly for this operation rather than calling
AtomicFile.openRead(), because AtomicFile may reconcile a backup during a
read. Do not call DownloadPaths.load/rebuild, DownloadIndex.list/update,
ChapterCache.save, recovery writers, or page download/repair functions.
The only file written is the generated TXT report under the app's private
cache directory. Share it through the existing non-exported FileProvider
with a narrowly scoped cache path.

A report match is a proposal for a later, separate operation. This feature
does not write .chapterid markers, alter download_paths.json or
downloads_index.json, move/delete pages, or start network requests.

## Alternatives

- Reuse automatic recovery immediately: insufficiently transparent for
  hundreds of existing folders and makes review of ambiguous matches harder.
- Match only by title: names can be truncated, renamed or duplicated.
- Trust a marker without checking duplicates and cached ownership: a copied
  marker can point to more than one physical folder.
- Export only the visible audit viewport: omits folders and cannot support
  a complete offline recovery review.

## Consequences and risks

The candidate set is limited to locally retained index/library/cache data.
A source removed before its name or chapter list was cached may remain
unmatched. A unique name match is diagnostic, not cryptographic proof.
Files can change after the audit snapshot; any later recovery must re-check
the marker, path, page integrity and current index revision. The report
may contain local source, series and chapter identifiers and should be
shared only with a trusted recipient.

## References

- [ADR 0007](0007-download-storage-inventory.md)
- [Download path recovery](../DOWNLOAD_PATH_INDEX_RECOVERY.md)
- `DownloadRecoveryDryRun.kt`, `DownloadStorageAudit.kt`,
  `DownloadPathNaming.kt`
