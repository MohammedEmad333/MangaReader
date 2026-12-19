# Architecture decision records

Each record documents one significant decision: the situation, what was
decided, what else was considered, and what it costs. Records are not edited
after acceptance except to change their status; a later decision supersedes an
earlier one with a new record.

Statuses: **Proposed** (implemented in an open pull request), **Accepted**
(merged to main), **Superseded by NNNN**, **Rejected**.

| # | Title | Status | Date |
|---|---|---|---|
| [0001](0001-backup-encryption.md) | Encrypt backups with AES-256-GCM | Accepted | 2026-12-06 |
| [0002](0002-extension-trust.md) | Verify extension signers and hashes before loading | Accepted | 2026-12-06 |
| [0003](0003-github-actions-security.md) | Least-privilege GitHub Actions and verified publishing | Accepted | 2026-12-06 |
| [0004](0004-preview-and-release-builds.md) | Non-debuggable preview build alongside the published debug APK | Accepted | 2026-12-06 |
| [0005](0005-network-policy.md) | Keep cleartext for sources, but never send credentials over it | Accepted | 2026-12-06 |
| [0006](0006-retain-download-index-on-partial-scans.md) | Retain download identity during partial storage scans | Accepted | 2026-12-09 |
| [0007](0007-download-storage-inventory.md) | Separate physical download inventory from index verification | Proposed | 2026-12-10 |
| [0008](0008-lifecycle-aware-download-index-refresh.md) | Keep download refreshes alive across foreground transitions | Proposed | 2026-12-10 |
| [0009](0009-read-only-download-recovery-dry-run.md) | Analyze unlinked downloads before applying recovery | Accepted | 2026-12-12 |
| [0010](0010-use-download-path-index-as-recovery-evidence.md) | Use the download path index as recovery evidence | Proposed | 2026-12-12 |
| [0011](0011-explain-unresolved-download-path-owners.md) | Explain unresolved download path-index ownership | Proposed | 2026-12-12 |
| [0012](0012-supplemental-download-path-owners.md) | Supplement missing download path owners from independent local metadata | Proposed | 2026-12-13 |
| [0013](0013-explain-unresolved-supplemental-owners.md) | Explain unresolved supplemental download owners | Proposed | 2026-12-14 |
| [0014](0014-use-verified-tachiyomi-marker-urls.md) | Use verified Tachiyomi marker URLs as supplemental recovery evidence | Proposed | 2026-12-14 |
| [0015](0015-bounded-reader-page-cache-and-chapter-preload.md) | Bound the reader page cache and preload the next chapter | Accepted | 2026-12-14 |
| [0016](0016-library-first-render-independent-of-download-verification.md) | Render Library independently of download verification | Proposed | 2026-12-18 |
| [0017](0017-reviewed-download-index-recovery.md) | Apply reviewed download links in stages | Accepted | 2026-12-19 |

To add one: copy the section layout of an existing record (Context, Decision,
Alternatives considered, Consequences, Risks, References), take the next
number, and add it to this table in the same pull request as the change.
