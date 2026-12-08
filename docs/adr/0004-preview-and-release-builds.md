# ADR 0004: Non-debuggable preview build alongside the published debug APK

- **Date:** 2026-12-06
- **Status:** Accepted (implemented in #527, merged 2026-12-06 UTC)

## Context

The APK users install from the `latest` release is the **debug** build type:
R8-shrunk, signed with the persistent CI key, but `android:debuggable=true`.
A debuggable app allows `run-as` (reading all app data, including source
credentials, over USB debugging) and JDWP attachment. The `release` build
type is not minified and has never been the distributed artifact.

The debug configuration is also the one validated with real extensions: AGP
disables R8's *optimiser* for debuggable builds, and the R8 rules have only
ever been proven in that mode.

## Decision

1. Add a `preview` build type: `initWith(release)`, **not debuggable**, same
   applicationId and the same CI signing key (so it updates an installed
   debug APK in place), R8 shrinking as on debug, **optimiser disabled** via
   `proguard-preview.pro` (`-dontoptimize`), resource shrinking off.
2. A separate `BuildConfig.DIAGNOSTICS` flag replaces uses of
   `BuildConfig.DEBUG` for user-visible diagnostics, so preview keeps them.
3. CI builds and verifies preview on every PR (and checks it is not
   debuggable), but **keeps publishing the debug APK** until preview has
   passed device checks with real Tachiyomi/Mihon and Aniyomi extensions.
   Switching the published asset is a separate, one-line change.
4. Enabling the R8 optimiser is a further separate change, after the same
   validation.

## Alternatives considered

- **Publish `release` instead:** not minified, larger, never validated.
- **Make debug non-debuggable:** breaks local development and Android
  Studio debugging.
- **Enable full optimisation now:** the reason for `-dontoptimize` is
  that extensions call host classes reflectively and by name; R8 inlining
  and class merging could break them in ways compilation cannot detect.

## Consequences

- Two shrunk build types to keep healthy until the switch.
- Release notes must tell users the published file name will change when the
  switch happens.

## Risks

- Shrinking without the optimiser is the validated configuration, but the
  non-debuggable manifest itself has not yet been run against every
  installed extension; that is the gate before switching.
- Users who rely on `run-as` or a debugger against the published app lose
  that once preview is published (intended).

## References

- Android: `android:debuggable`, `run-as`; AGP R8 behaviour for debuggable
  variants.
- `app/build.gradle.kts`, `app/proguard-rules.pro`, `app/proguard-preview.pro`.
