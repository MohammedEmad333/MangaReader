# ADR 0014: Use verified Tachiyomi marker URLs as supplemental recovery evidence

- **Date:** 2026-12-14
- **Status:** Proposed

## Context

TachiyomiSourceAdapter prefixes a manga source ID with `tachi:`. TachiyomiModelMapper stores a series ID as `<numeric-source-id>:<manga-url>` and a chapter ID as `<numeric-source-id>:<chapter-url>`. Some legacy download path-index entries have a missing source or series owner even though the chapter marker and saved Library still retain these values.

## Decision

Add a read-only parser for the exact numeric-source-ID plus URL form. A numeric source prefix may supplement a missing source owner only when the same source ID has a persisted SourceNames entry matching the stored source folder under the existing owner-derived naming rule. Malformed numeric-prefixed markers are rejected and may not fall back to weaker name-only source inference.

For a missing series owner, compare the chapter URL with source-qualified Library series IDs for the same numeric source ID. Accept only a unique exact URL, same resource path under the defined query rule, or strict path-segment ancestor on the same origin. Reject ambiguous results, different origins, prefix collisions, dot segments, fragments, user info, unsupported schemes and malformed URLs. If URL evidence yields no match, the existing unique sanitized Library-title match may be used. If URL evidence yields multiple matches, do not fall back to title matching.

All candidates continue through the existing physical path, marker uniqueness, duplicate identity and existing path-conflict checks. This analysis performs no network requests and writes no markers or indexes.

## Alternatives considered

- Trust the numeric prefix alone: rejected because corrupted or transplanted markers could assign a folder to the wrong extension.
- Match only Library titles: insufficient for renamed titles and the observed unresolved folders.
- Fetch source pages or resolve URLs over the network: rejected because a dry run must remain local and deterministic.
- Choose the first URL/title match: unsafe under collisions.

## Consequences, trade-offs, and risks

Some missing-owner cases may gain a uniquely corroborated candidate, especially when Library titles changed but source URLs remain stable. Sources whose series URLs are not ancestors of chapter URLs will remain unresolved unless the strict title fallback matches. A proposal is not authorization to recover; any later write path must re-check integrity, marker uniqueness, paths, owner maps and index revision immediately before writing.

## References

- [ADR 0009](0009-read-only-download-recovery-dry-run.md)
- [ADR 0012](0012-supplemental-download-path-owners.md)
- [ADR 0013](0013-explain-unresolved-supplemental-owners.md)
- [Download path recovery](../DOWNLOAD_PATH_INDEX_RECOVERY.md)
- `TachiyomiSourceAdapter.kt`
- `TachiyomiModelMapper.kt`
- `DownloadRecoveryMarkerIdentity.kt`
- `DownloadRecoverySupplementalOwners.kt`
