# Security policy

## Supported versions

Only the newest build on the rolling [`latest` prerelease](https://github.com/MohammedEmad333/MangaReader/releases/tag/latest)
receives fixes. There are no maintained older branches.

## Reporting a vulnerability

Please **do not open a public issue** for a vulnerability.

Report it privately through GitHub: **Security → Report a vulnerability** on
this repository. If that button is not shown, private vulnerability reporting
has not been enabled yet; open an issue that says only "security report —
please contact me" (no details) and the maintainer will arrange a private
channel.

Include the affected version (Settings → Advanced → About), what an attacker
can do, and the steps to reproduce. You will get an acknowledgement as soon
as the maintainer sees the report; this is a volunteer project with no
guaranteed response time.

## Scope

In scope:

- the Yomu app (`app/`) and the `source-api` compatibility layer;
- the extension APKs and `repo/` index published by this repository;
- the build and release workflows in `.github/workflows/`.

Out of scope: third-party extensions and repositories (report to their
maintainers), and the content of the sites sources connect to.

## Security model, briefly

- **Extensions run inside Yomu's process with all of its permissions.**
  Yomu checks their signer and, where available, their hash (see
  [ADR 0002](docs/adr/0002-extension-trust.md)), but cannot sandbox them.
  Install only extensions you trust.
- **Backups** are encrypted (AES-256-GCM): manual ones with your password,
  automatic ones with a key that never leaves this device
  ([ADR 0001](docs/adr/0001-backup-encryption.md)). Older plain backups can
  still be restored and are labelled as unencrypted.
- **Network:** HTTP sources still work, but `Authorization` headers are refused
  and cookies withheld for remote HTTP hosts, and the challenge WebView only
  uses HTTPS for remote sites ([ADR 0005](docs/adr/0005-network-policy.md)).
  Credentials an extension sends in a form body or custom header cannot be
  blocked: do not reuse passwords on remote HTTP sources.
- **Releases** are signed and published only by a manual CI run on `main`
  with publishing explicitly enabled (never automatically on a push); the signing
  certificate SHA-256 is
  `55c2530072c03e5738d31cb005f60156a9b8170f3457c551abd88c8e0d391701`.
  An APK signed by anything else is not from this project.
