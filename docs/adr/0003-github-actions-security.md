# ADR 0003: Least-privilege GitHub Actions and verified publishing

- **Date:** 2026-12-06
- **Status:** Accepted (implemented in #527, merged 2026-12-06 UTC)

## Context

The single `build` job ran pull-request code with `contents: write`, wrote
the shared Gradle cache from any branch, kept the checkout token on disk,
and decoded the signing keystore in the same job that executed project build
scripts. Every push to `main` signed and published automatically, so
merging several pull requests in a row would have published several builds
under the same `versionCode`/`versionName`. Publishing ran
`gh release edit latest --target <sha>`, which changes the release metadata
but never moves an existing tag; the `latest` tag stayed on the 0.294 commit
while the release claimed 0.339.

Branch protection on `main` already requires a check named `build`.

## Decision

1. Workflow default `permissions: contents: read`.
2. Jobs: `validate` → `unit-tests` → `package` → `build` (aggregate gate,
   the required check, fails unless every stage succeeded) → `signed-build`
   → `publish` (which ends with release verification).
3. **Pull requests and pushes to `main`** run only validation, unit tests,
   debug/preview packaging and the `build` gate. They never sign, publish,
   modify release assets or move a tag.
4. **Signing** (`signed-build`) runs only for a manual `workflow_dispatch`
   on `main` in this repository. It uses the `release` environment, has a
   read-only token, builds with all Gradle caches disabled so a cache
   poisoned by another branch cannot reach signed output, and verifies every
   APK's certificate against the pinned fingerprint and that the preview
   build is not debuggable. The optional `release` input also builds the
   release APK.
5. **Publishing** (`publish`) additionally requires the explicit `publish`
   input (default `false`). It is the only job with `contents: write`, has
   no signing secrets, is serialised and never cancelled mid-way.
6. **Version validation** (`scripts/check_release_version.sh`), run before
   signing and again before publishing: `versionName` must be numeric, have
   `docs/releases/v<version>.md`, and be strictly newer than the published
   `Yomu v<version>`; the same version is never published twice, and if the
   published version cannot be determined the run stops.
7. Every publishing precondition — `main` has not moved, the version check,
   and a dry run of the tag move — runs **before anything is written**.
8. The `latest` tag is moved **fast-forward only** by
   `scripts/sync_latest_tag.sh` (refuses any other move; has `--dry-run`),
   then the release's assets, target and tag SHA are verified.
9. All third-party actions are pinned to full commit SHAs with the version in
   a comment; Dependabot groups their updates.
10. `persist-credentials: false` on every checkout; the Gradle cache is
    read-only except on `main`. Only pull-request runs are cancelled by a
    newer commit, so a push can never cancel a manual release run.

## Alternatives considered

- **Publish on every push to `main`:** convenient, but every merge became a
  release, including intermediate states, with duplicate version numbers.
- **`pull_request_target`:** never — it would run PR code with secrets.
- **Delete and recreate the tag on every publish:** simpler but rewrites a
  public ref and breaks anyone who pinned it.
- **Required reviewers on the `release` environment:** recommended once
  there is a second maintainer; with a solo owner it would block every
  release, so it is left as an optional manual step.

## Consequences

- A release is a deliberate act: bump the version and add release notes in a
  pull request, merge it, then run **Build APK** manually with `publish`.
- The signed build is slower (no cache).
- The `release` environment is created by GitHub on first use; its
  protection rules must be configured in Settings.
- If `main` is ever rewritten, the tag sync fails loudly instead of moving the
  tag backwards; a maintainer must decide.

## Risks

- The first manual publish moves the `latest` tag from the 0.294 commit to
  the newest `main` commit — expected, but visible to anyone tracking it.
- Forgetting the version bump is caught by the version check rather than
  producing a duplicate release.
- Pinned SHAs go stale without Dependabot; the grouped update keeps them
  moving.

## References

- GitHub Docs: *Security hardening for GitHub Actions*; *Using environments
  for deployment*; `GITHUB_TOKEN` permissions; `workflow_dispatch` inputs.
- `.github/workflows/build.yml`, `scripts/check_release_version.sh`,
  `scripts/sync_latest_tag.sh`, `scripts/verify_apk.sh`,
  `docs/RELEASE_SIGNING.md`.
