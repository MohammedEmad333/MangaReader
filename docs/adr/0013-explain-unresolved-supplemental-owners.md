# ADR 0013: Explain unresolved supplemental download owners

- **Date:** 2026-12-14
- **Status:** Proposed

## Context

The read-only download recovery dry run can supplement a missing path-index
source or series owner only when persisted `SourceNames` and source-qualified
Library metadata provide one unique match. The previous report showed the
path-index owner issue but did not distinguish why this independent evidence
failed to produce a candidate.

## Decision

For each unresolved missing-source or missing-series owner, attach a
read-only diagnostic reason based on the current path-index, SourceNames and
Library snapshots. Distinguish:
- no persisted source names;
- persisted source names exist but none matches the stored folder;
- multiple source IDs match the stored source folder;
- a uniquely matching source ID is already mapped to another folder;
- no saved Library series exists for the source;
- no Library title matches the stored series folder;
- multiple Library series titles match;
- a matching series ID is already mapped to another folder;
- a source and series candidate exist but the supplemental resolver did not
  produce a candidate;
- insufficient or unsafe path evidence.

Include source/series folder names and matching IDs where available. Do not
select an owner, alter candidate eligibility, repair either index, write
markers, move/delete pages, or make network requests.

## Alternatives considered

- Keep one generic unresolved reason: safe but hides the missing evidence.
- Guess from folder names or a first matching Library entry: unsafe under
  collisions, renamed extensions and stale mappings.
- Repair the path index during dry run: violates the read-only contract.

## Consequences, trade-offs, and risks

The report makes the remaining cases actionable for manual investigation
without authorizing recovery. Reasons describe only the persisted snapshot;
they are not proof that an owner can be safely restored. Any future write path
must independently verify page integrity, marker uniqueness, current paths,
owner mappings and index revision immediately before writing.

## References

- [ADR 0009](0009-read-only-download-recovery-dry-run.md)
- [ADR 0012](0012-supplemental-download-path-owners.md)
- [Download path recovery](../DOWNLOAD_PATH_INDEX_RECOVERY.md)
- `DownloadRecoveryUnresolvedDiagnostics.kt`
- `DownloadRecoveryDryRun.kt`
