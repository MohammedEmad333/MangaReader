# ADR 0002: Verify extension signers and hashes before loading

- **Date:** 2026-12-06
- **Status:** Accepted (implemented in #526, merged 2026-12-08 UTC)

## Context

Extensions are APKs loaded with a `PathClassLoader` into Yomu's own process:
they get every permission Yomu has and can read every source's credentials.
They come from repositories the user adds. Before this change Yomu checked
neither who signed an APK nor whether a later update came from the same
signer, so a compromised repository or network path could replace an
installed extension with arbitrary code.

Repository indexes are not signed by anyone in this ecosystem, and Yomu's own
repository rebuilds its APKs on every push.

## Decision

1. **Signer continuity (TOFU per package).** The first time an extension is
   installed through Yomu (or, for extensions installed before this change,
   the first time it loads after upgrading), its signing certificates are
   recorded. Later, an extension whose signer differs is **not loaded**; it
   is listed as blocked until the user reviews it.
2. **Install-time checks** before Android's installer is opened:
   - package name in the APK must match the index entry;
   - if the index provides `sha256`, the downloaded file must match it;
   - if the repository's `repo.json` declares `signingKeyFingerprint`, the APK
     must be signed by it; if that fingerprint changes from the one recorded
     for the repository, the user must approve;
   - an update signed by a different certificate than the installed copy is
     refused (Android would refuse it too, but later and less clearly).
3. **Unverified sources need approval.** A repository without a declared
   signer requires an explicit "Install anyway" for each install; bulk
   updates never auto-approve.
4. **Pins only from evidence.** The SeriesHub repository in this project is
   pinned to the certificate extracted from its published, signed release
   APKs (`55c25300…0d391701`). No fingerprint is ever typed in from memory.
5. **No index-signature claim.** Yomu does not verify signatures over
   `index.min.json` and the UI does not suggest it does.

## Alternatives considered

- **Signed indexes (e.g. minisign/ed25519):** the right long-term answer but
  requires every repository maintainer to sign; none currently do.
- **Allow-list of known repositories only:** breaks the user-defined
  repositories that are the point of the feature.
- **Load extensions in a separate process / isolated sandbox:** would break
  the Tachiyomi/Aniyomi ABI, which assumes in-process calls.

## Consequences

- A legitimate signer change (maintainer rotated keys) now needs the user to
  uninstall the old extension, review the warning, and reinstall.
- Hash verification only applies when an index publishes `sha256`.
- The trust store (`extension_trust` preferences) is device-local and not
  part of backups, so a restore on a new device starts TOFU again.

## Risks

- TOFU does not protect the very first install from a malicious source.
- Migration trusts whatever was installed at upgrade time.
- Android below 9 reports only the first signer of multi-signer APKs.

## References

- Android `PackageManager.GET_SIGNING_CERTIFICATES`, APK Signature Scheme
  v2/v3.
- Code: `ExtensionTrustPolicy.kt`, `ExtensionTrust.kt`,
  `ExtensionInstaller.kt`, `ExtensionPackageLoader.kt`,
  `BuiltInExtensionRepos.kt`, `repo/repo.json`.
