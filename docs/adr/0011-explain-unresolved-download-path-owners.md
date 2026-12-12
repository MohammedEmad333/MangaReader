# ADR 0011: Explain unresolved download path-index ownership

- **Date:** 2026-12-12
- **Status:** Proposed

## Context

The recovery dry run can identify that a chapter ID has no unique source or
source-qualified series owner, but its previous report collapsed missing
owners, duplicate owners, and malformed chapter paths into one unresolved
category. That prevents a reviewer from determining which index relationship
needs investigation.

## Decision

Preserve the existing exact-folder ownership rule and attach a read-only
diagnostic reason to each unresolved chapter mapping. Distinguish invalid or
unsafe chapter paths, missing source owners, ambiguous source owners, missing
source-qualified series owners, and ambiguous source-qualified series owners.
Include the relevant folder names and competing IDs in each explanation, and
summarize counts by reason in the dry-run report.

Do not choose among competing owners or infer missing IDs. Do not change the
recovery disposition, write markers, rebuild or repair either index, move or
delete pages, or make network requests.

## Alternatives considered

- Keep a single unresolved-owner reason: safe, but it hides whether the source
  or series map is missing, duplicated, or malformed.
- Select the first matching owner: risks binding pages to the wrong source or
  series when maps contain duplicate folder names.
- Attempt recovery while diagnosing: violates the read-only contract and
  couples investigation to irreversible filesystem/index changes.

## Consequences, trade-offs, and risks

The report becomes actionable for manual investigation while retaining the
existing fail-closed ownership policy. It may reveal that a folder is blocked
by duplicate or missing metadata, but it cannot repair that metadata. A later
recovery operation remains a separate decision and must independently verify
page integrity, marker uniqueness, current paths, and index revision.

## References

- [ADR 0009](0009-read-only-download-recovery-dry-run.md)
- [ADR 0010](0010-use-download-path-index-as-recovery-evidence.md)
- [Download path recovery](../DOWNLOAD_PATH_INDEX_RECOVERY.md)
- `DownloadRecoveryDryRun.kt`
