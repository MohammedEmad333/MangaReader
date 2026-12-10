# ADR 0008: Keep download refreshes alive across foreground transitions

- **Date:** 2026-12-10
- **Status:** Proposed

## Context

The signed preview of ADR 0007 was tested on a real device. The first
indexed list appeared after about 20 seconds (337 verified chapters).
After switching to another app and returning, the UI showed a previously
verified list and another pending scan. The ON_RESUME handler
unconditionally invalidated the index, cancelling otherwise valid work.
Storage audit was also gated on full legacy reconciliation.

## Decision

Separate foreground reattachment from invalidation. Requests with the same
configured storage, permission, shallow root availability observation
and mutation revision share active work regardless of elapsed time. Reuse
successful completed UI results for five minutes, measured by a monotonic
clock. Poll once a minute while the Downloads tab is foregrounded.
A changed key, explicit refresh, or expiry starts a new verification;
errors are retryable. The lightweight observation does not detect every
external file modification.

Publish the currently verified index before potentially expensive legacy
reconciliation, even when a prior display snapshot exists. Seed the disposable
display cache on a first successful nonempty quick check, but do not overwrite
existing history with a partial quick result. Display phase-local progress
with actual chapter/metadata counts where a total is known. A slow scan is
not by itself an error or a reason to restart it.

Allow the read-only physical storage audit during indexing. It uses a
published immutable path map and cached resolved base rather than waiting
on the legacy path-recovery lock or performing a write probe. If these
snapshots are not available, show physical totals with ownership unknown.
The audit is not authorization to mutate files.

## Alternatives

- Unconditional invalidation on resume: restarts slow work and delays audit.
- Persist integrity results as proof of content: unsafe after file changes.
- Block audit until recovery completes: obscures missing-download evidence.
- Run complete inventory at every foreground transition: excessive work.

## Consequences and risks

A recently verified UI list can lag external changes until the next poll
or explicit refresh. Reader and repair integrity checks remain independent;
stale display snapshots cannot authorize actions. Permission, root
availability and revision changes trigger reconciliation. A physical audit
may overlap indexing and consume additional IO; its bindings are a snapshot,
not an atomic filesystem view. The five-minute interval is an initial
policy, not a measured performance guarantee. Actual Android latency and
missing-file reconciliation need another real-device preview test.

## References

- [ADR 0007](0007-download-storage-inventory.md) (the lifecycle policy in its
  scale regression section is revised; inventory and integrity decisions
  remain applicable).
- [Download path recovery](../DOWNLOAD_PATH_INDEX_RECOVERY.md)
- `DownloadIndexCoordinator.kt`, `DownloadRefreshStorage.kt`,
  `DownloadIndexScan.kt`, `DownloadsTab.kt`, `DownloadStorageAudit.kt`
