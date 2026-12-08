# Release signing

The release workflow supports reconstructing `release.keystore` from the GitHub Actions secret `RELEASE_KEYSTORE_BASE64`.

## 1. Back up the current release key

Keep the existing `release.keystore` in at least one secure offline location before removing it from Git. Android app updates must be signed with the same release key as previous releases.

Do not regenerate the release key for an existing published signing identity.

## 2. Encode the keystore

On Linux:

```bash
base64 -w 0 release.keystore > release.keystore.base64
```

On macOS:

```bash
base64 < release.keystore | tr -d '\n' > release.keystore.base64
```

Copy the resulting single-line value. Do not commit the encoded file.

## 3. Add GitHub Actions secrets

Repository → Settings → Secrets and variables → Actions → New repository secret.

Create:

- `RELEASE_KEYSTORE_BASE64` — the complete base64-encoded keystore.
- `RELEASE_KEYSTORE_PASSWORD` — the existing release keystore/key password expected by the Gradle signing configuration.

The workflow decodes `RELEASE_KEYSTORE_BASE64` into `release.keystore` only in a **manual** run of **Build APK** on `main` (Actions → Build APK → Run workflow). Pull requests, pushes to `main` and runs on other branches never see the key, never sign and never publish.

The same key signs **every** APK published from main: the app's debug APK that users install from the `latest` release, the extension APKs in `repo/`, and the optional release APK. Android only accepts an update signed by the same certificate, so this key must never change. Its certificate SHA-256 is:

```text
55c2530072c03e5738d31cb005f60156a9b8170f3457c551abd88c8e0d391701
```

CI checks every APK against this value (`scripts/verify_apk.sh --signer`) before uploading it. To check an APK yourself: `apksigner verify --print-certs Yomu-*.apk`.

## Publishing a release

1. Merge the pull request that bumps `versionCode`/`versionName` and adds `docs/releases/v<version>.md`.
2. Actions → **Build APK** → **Run workflow**, branch `main`.
3. Tick **publish** (and **release** if the release APK is wanted), then run.

The run signs, verifies the signer and the non-debuggable preview, then publishes only if:

- the version is strictly newer than the published `Yomu v<version>` (the same version is never published twice);
- the release notes file exists;
- the published version can be determined (otherwise it stops);
- `main` has not moved since the run started;
- the `latest` tag can be fast-forwarded to this commit (checked before anything is written).

It then uploads the assets, fast-forwards the `latest` tag, and verifies assets, release target and tag SHA.

## 4. Verification completed

Run the **Build APK** workflow manually with the release option enabled.

Confirm that:

1. unit tests pass;
2. the debug APK builds;
3. the release APK builds;
4. the release APK is signed successfully;
5. the release APK can update an installation signed with the previous release artifact.

This verification has been completed successfully, and the tracked `release.keystore` has been removed from the current repository tree.

## 5. Current repository state

The release keystore is no longer tracked. The repository already ignores `*.keystore`, so it should not be accidentally re-added.

## History cleanup

Removing the file from the current branch does **not** remove it from Git history.

Audit (2026-12-06, every branch and tag): no `*.keystore`, `*.jks` or
`*.p12` object is reachable in this repository's history, and the only
password literal ever committed in a build file was the standard Android
debug-keystore password (`debug.keystore`, removed in #7). The release key's
password has always come from the environment. If a release keystore was ever
pushed under another name or in rewritten history, the owner should treat it
as exposed, because the repository is public and may have been cloned.

A full history purge requires rewriting repository history (for example with `git filter-repo`) and force-pushing rewritten refs. That operation invalidates existing clones and should be scheduled separately after collaborators are informed.

Rewriting history is not done by automation in this repository; it needs the owner's explicit decision.
