# ADR 0012: Supplement missing download path owners from independent local metadata

- **Date:** 2026-12-13
- **Status:** Proposed

## Context

The read-only recovery dry run explains missing source and source-qualified
series owners in `download_paths.json`. Some complete unlinked folders retain
a chapter-to-path mapping while the source or series owner map is missing.
Independent persisted source names and Library entries may still identify a
unique owner.

Chapter IDs are source-local in this application. `DownloadItem` stores
`sourceId` and `chapterId` separately, so a chapter marker is not a reliable
source-ID encoding.

## Decision

For safe three-segment chapter paths with a missing source or series owner
only, add a supplemental, read-only candidate resolver.

- For a missing source owner, compare the stored source folder against all
  nonblank persisted `SourceNames` entries using the same sanitized folder
  name and owner-derived suffix rule as download naming. Accept only one
  matching source ID.
- For a missing series owner, use only the source ID already uniquely resolved
  by the path index.
- In either case, require exactly one Library entry for that source whose
  sanitized title matches the stored series folder.
- Never parse a source ID from a chapter marker or infer one from a title.
- Do not supplement invalid paths, duplicate source/series owners, existing
  conflicting mappings, missing metadata, or multiple matching owners.

Feed supplemental candidates through the existing dry-run matcher. The marker
and physical folder must still match the chapter path; duplicate markers,
path conflicts and one-identity-to-many-folder conflicts remain blocking.
Label supplemental evidence in the candidate report and remove successfully
supplemented IDs from the unresolved-owner diagnostics.

## Alternatives considered

- Keep all missing owners unresolved: safest, but ignores independent
  persisted source-name and Library metadata that can uniquely identify some
  owners.
- Parse a source ID from the chapter marker: invalid because source and chapter
  IDs are stored separately and chapter IDs are source-local.
- Infer source or series from folder names alone: unsafe because names can
  collide, be truncated, renamed or be reused by different extensions.
- Select the first matching source or Library entry: unsafe when names collide.
- Repair the index during the dry run: violates the read-only contract.

## Consequences, trade-offs and risks

Some missing-owner cases may become diagnostic proposals without changing any
download folder or index. Cases with incomplete, stale, renamed or ambiguous
metadata remain unresolved. A candidate is not authorization to recover:
any later write path must independently re-check page integrity, marker
uniqueness, current paths, owner mappings and index revision immediately
before writing.

## References

- [ADR 0009](0009-read-only-download-recovery-dry-run.md)
- [ADR 0010](0010-use-download-path-index-as-recovery-evidence.md)
- [ADR 0011](0011-explain-unresolved-download-path-owners.md)
- [Download path recovery](../DOWNLOAD_PATH_INDEX_RECOVERY.md)
- `DownloadRecoverySupplementalOwners.kt`
- `DownloadRecoveryDryRun.kt`
