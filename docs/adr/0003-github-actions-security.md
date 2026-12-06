# ADR 0003: Least-privilege GitHub Actions and verified publishing

- **Date:** 2026-12-06
- **Status:** Proposed (PR: ci/security-hardening-preview-build)

## Context

The single `build` job ran pull-request code with `contents: write`, wrote
the shared Gradle cache from any branch, kept the checkout token on disk,
and decoded the signing keystore in the same job that executed project build
scripts. Publishing ran `gh release edit latest --target <sha>`, which
changes the release metadata but never moves an existing tag; the `latest`
tag stayed on the 0.294 commit while the release claimed 0.339.

Branch protection on `main` already requires a check named `build`.

## Decision

1. Workflow default `permissions: contents: read`.
2. Jobs: `validate` → `unit-tests` → `package` → `build` (aggregate gate,
   the required check, fails unless every stage succeeded) → `signed-build`
   → `publish`.
3. **Signing** (`signed-build`) runs only for main in this repository (push,
   or a manual dispatch on main), uses the `release` environment, has a
   read-only token, and builds with all Gradle caches disabled so a cache
   poisoned by another branch cannot reach signed output. It verifies every
   APK's certificate against the pinned fingerprint.
4. **Publishing** (`publish`) is the only job with `contents: write`, has no
   signing secrets, runs only for pushes to main, never cancels mid-way,
   and skips commits that are no longer the head of main.
5. The `latest` tag is moved **fast-forward only** by
   `scripts/sync_latest_tag.sh` (refuses any other move; has `--dry-run`),
   then the release's assets, target and tag SHA are verified.
6. All third-party actions are pinned to full commit SHAs with the version in
   a comment; Dependabot groups their updates.
7. `persist-credentials: false` on every checkout; the Gradle cache is
   read-only except on main.

## Alternatives considered

- **`pull_request_target`:** never — it would run PR code with secrets.
- **Delete and recreate the tag on every publish:** simpler but rewrites a
  public ref and breaks anyone who pinned it.
- **Required reviewers on the `release` environment:** recommended once
  there is a second maintainer; with a solo owner it would block every
  publish, so it is left as an optional manual step.

## Consequences

- Publishing takes longer (no cache for the signed build).
- The `release` environment is created by GitHub on first use; its
  protection rules must be configured in Settings.
- If main is ever rewritten, the tag sync fails loudly instead of moving the
  tag backwards; a maintainer must decide.

## Risks

- The tag will move from 0.294 to the newest main commit on the first publish
  after merge — expected, but visible to anyone tracking the tag.
- Pinned SHAs go stale without Dependabot; the grouped update keeps them
  moving.

## References

- GitHub Docs: *Security hardening for GitHub Actions*; *Using environments
  for deployment*; `GITHUB_TOKEN` permissions.
- `.github/workflows/build.yml`, `scripts/sync_latest_tag.sh`,
  `scripts/verify_apk.sh`.
