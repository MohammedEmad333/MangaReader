# Repository maintenance and branch lifecycle

This document describes the current repository workflow and the November 2026 branch cleanup. It is operational guidance, not a substitute for verifying live GitHub settings.

## Branch and pull-request policy

- `main` is the integration branch. Create short-lived topic branches from current `main`.
- Separate behavior changes, dependency upgrades and maintenance whenever practical.
- Open a pull request describing the change, compatibility risks and validation.
- Run the **Build APK** workflow for the exact PR head commit. Merge only if the relevant required checks have completed successfully. A successful workflow on an older SHA does not validate the current PR head.
- Prefer squash merging for focused changes. Confirm that the repository's **Automatically delete head branches** setting is enabled; this is a GitHub repository setting, not a guarantee enforced by this document.
- Keep failed dependency-update PRs closed until the compatibility problem has been fixed and verified. Do not bypass failing checks.

## Local verification

Requirements and build commands are maintained in [the repository README](../README.md).

```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug
```

For changes affecting external extensions, reader persistence, downloads or filesystem access, also run relevant manual Android-device checks.

## Historical branches and recovery

In the November 2026 cleanup, old working branches were removed after a Git-tag archival procedure was run. The branch list was independently checked afterwards: only `main` remained, with no open PRs. Archived tags were not individually audited by the repository review; before restoring historical code, inspect the tag and its contents.

The AVIF Coder 3.0.0 dependency PR **#403** was closed without merging after an unsuccessful Build APK check. Keep its breaking API change separate from unrelated work. Version **2.2.1** was previously built and merged. Investigate decoder API and extension compatibility before attempting another 3.x upgrade.

To inspect archive tags from a Git checkout:

```bash
git fetch --tags origin
git tag -l 'archive/2026-cleanup/*'
git show --stat '<archive-tag>'
```

A tag preserves a historical commit; it does **not** mean that the branch's work was incorporated into `main`. When restoring useful changes, create a new branch from current `main`, cherry-pick or port selectively, add tests, and open a new PR.

## Preventing branch accumulation

Review open PRs and remote branches periodically. Before deleting a stale unmerged branch, inspect its diff against `main`, ensure any unique work is recoverable, and confirm it is not used by an open PR. Protected/default branches must never be deleted. Avoid force pushes during cleanup.

## Recent change references

- **#454:** confirmed clearing failed-download entries before executing the clear action; merged after Build APK #1411 succeeded.
- **#403:** AVIF Coder 3.0.0 update; closed without merge because Build APK #1410 failed.

Always consult live GitHub PR and workflow state for the latest status.

## December 2026 branch review

Six branches besides `main` existed on 2026-12-06. None has an open PR.
Compared with `main` at `15b92a4` (patch-id comparison, `git cherry`):

| Branch | Behind / ahead of main | Unique commits | Finding |
|---|---|---|---|
| `fix/asura-show-webview-during-stalled-load-v0337` | 7 / 0 | 0 | Fully merged (#518). Safe to delete. |
| `fix/reader-reliability-0297` | 92 / 0 | 0 | Fully merged. Safe to delete. |
| `perf/reader-initial-position-v0306` | 83 / 0 | 0 | Fully merged. Safe to delete. |
| `perf/reader-inspection-cache-order-v0307` | 82 / 0 | 0 | Fully merged. Safe to delete. |
| `perf/reader-progress-writes-v0302` | 87 / 0 | 0 | Fully merged. Safe to delete. |
| `feat/backup-recovery-ux-v0322` | 67 / 5 | 5 | Unique work, never opened as a PR. Main has since gained its own, more complete versions of last-attempt status, health projection, bounded archive scan and safe retry. The one missing idea — coarse failure categories shown in Settings — was ported onto current code in the backup-encryption PR. **Keep the branch** (or archive it as a tag) until that PR merges; do not merge it, it would revert newer code. |

No branch was deleted by this review. Deleting the five fully merged
branches is safe and can be done by the owner; archive tags under
`archive/2026-cleanup/` must be kept.
