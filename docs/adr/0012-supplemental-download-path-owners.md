# ADR 0012: Supplement missing download path owners from independent local metadata

- **Date:** 2026-12-13
- **Status:** Proposed

## Context

The read-only recovery dry run now explains missing source and source-qualified
series owners in `download_paths.json`. Some complete unlinked folders have a
chapter marker whose Tachiyomi source identifier is intact, while the path
index lacks the corresponding source or series owner mapping. A strict
path-index-only resolver therefore cannot construct a candidate even when
independent local metadata may still identify the owner.

## Decision

For chapter mappings with a safe stored three-segment path and a missing
source or series owner only, add a supplemental, read-only candidate resolver.

- Parse a source ID only from the exact Tachiyomi marker form
  `<numeric-source-id>:<non-empty-chapter-url>`.
- For a missing source owner, require the parsed `tachi:` source ID to have a
  persisted `SourceNames` value matching the stored source folder under the
  same sanitized name and owner-derived suffix rule used by download naming.
- For a missing series owner, require the path index to have already resolved
  exactly one source owner and require the marker source ID to agree with it.
- In both cases, require exactly one Library entry for that source whose
  sanitized title matches the stored series folder. A zero or multiple match
  remains unresolved.
- Do not supplement invalid paths, duplicate source/series owners, conflicting
  existing mappings, non-Tachiyomi IDs, or missing independent metadata.

Feed candidates into the existing dry-run matcher. The physical folder must
still match the candidate's source, series and chapter path, and the ordinary
duplicate-marker, path-conflict and multi-folder checks remain in force.
Supplemental evidence is labelled in the report.

## Alternatives considered

- Keep all missing owners unresolved: safest but ignores independent source
  marker and Library metadata that can sometimes provide a unique owner.
- Infer source or series from folder names alone: unsafe because names can
  collide, be truncated, renamed or be reused by different extensions.
- Select the first matching Library entry: unsafe when series titles or IDs
  are duplicated.
- Repair the index during the dry run: violates the read-only contract and
  couples diagnosis to persistent mutation.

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
