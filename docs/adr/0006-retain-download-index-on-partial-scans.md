# ADR 0006: Retain download identity during partial storage scans

- **Date:** 2026-12-09
- **Status:** Accepted

## Context

A device report showed the Downloads view changing from 22 saved chapters to
two while the selected folder was unavailable or a scan was still running.
The recovery builder previously wrote only verified and newly recovered
records, discarding previously indexed identities when their files could
not be reached. The shared write-probe filename also permitted concurrent
storage resolution to interfere.

## Decision

Recovery merges recovered identities into the latest index in one synchronized,
atomic read-modify-write operation. It never removes records merely because a
read or verification failed. An index parse failure prevents mutation.
The visible list still requires actual page integrity; retained metadata is
not a promise that a chapter is playable.

Storage resolution serializes its cached decision and uses independent
temporary write probes. Chapter-marker scans collect evidence across the active, selected and
internal fallback roots before resolving conflicting paths. Known mapped
chapters can be found in those roots. Alternate readable-tree paths require
matching chapter markers; copies are not combined. Legacy hashed paths remain
supported. Unmarked recovery remains scoped to the active root, not guessed
across alternate trees.

The Downloads tab revalidates on refresh and when the activity resumes,
and distinguishes verified counts from retained but unverified records.
Retry reopens the legacy recovery gate. A fallback scan does not consume
the recovery stamp, and a failed index write cannot stamp recovery complete.

## Alternatives considered

- Replace the index with only current verified chapters: loses recovery metadata
  when storage is temporarily unavailable.
- Display every stored record as downloaded: falsely offers inaccessible or
  incomplete chapters.
- Search arbitrary storage directories or merge files from duplicate folders:
  risks incorrect source identity and unsafe file operations.

## Consequences and risks

Existing JSON formats and application identity remain unchanged. Metadata may
remain for files deleted outside the application; these records are not shown as
verified offline. Full scans still do disk I/O and may take time. This change
does not introduce a history of previously selected folders, automatic
name-based recovery of unmarked alternate-tree folders, or new bulk-delete
semantics. Reorganisation is restricted to legacy hash directories and
refuses to replace any occupied destination; cross-volume copies are verified
before the source is removed. Changing the configured location through
the separate storage mover and deleting all known copies require independent
validation. Retained records for intentionally removed chapters may still
need cleanup; the unverified count does not imply a chapter still exists.
Real-device verification of permission revocation and restoration is required.

## References

- [Download path index resilience](../DOWNLOAD_PATH_INDEX_RECOVERY.md)
- `StorageLocation.kt`, `DownloadsStore.kt`, `DownloadIndexStorage.kt`,
  `DownloadIndexBuilder.kt`, `DownloadsTab.kt`
