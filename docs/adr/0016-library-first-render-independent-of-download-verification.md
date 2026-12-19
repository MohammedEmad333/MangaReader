# 0016 Render Library independently of download verification

Date 2026-12-18
Status Proposed

## Context

Downloaded IDs consumed 14,804 ms of a reported 15,838 ms startup work sum.
Even IO-dispatched verification delayed group construction because its result
was an arrangement input.

## Decision and rationale

Remove the Library Downloaded filter and ignore the legacy lib_f_dl value
without deleting it. Downloads already offers a dedicated view. Keep badgeDl
as an optional display setting. Arrange rows first and verify badges separately
on IO. Check cancellation between chapters and pages. Recheck revision and
storage path plus permission before publication. Prefer full recovery results
over concurrent badge scans.

## Alternatives considered

Keeping the filter would still gate filtered startup. Trusting index records
would mislabel missing or corrupt downloads. Removing badges would discard
a useful preference.

## Consequences

The first populated grid draw has an independent process-relative marker.
Badges can appear later. Same-storage refreshes can retain previous IDs.
The Downloads tab and offline reader retain their verification responsibilities.

## Risks

Individual filesystem calls can delay cancellation. Transient failures can
leave badges absent or briefly stale. Retry twice, then wait for another
refresh. Never authorize offline access using badge state.

## References

- [Measurement protocol](../PERFORMANCE.md#first-populated-library-grid)
- [Index retention](0006-retain-download-index-on-partial-scans.md)
- [Lifecycle-aware refresh](0008-lifecycle-aware-download-index-refresh.md)
