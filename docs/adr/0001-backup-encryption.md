# ADR 0001: Encrypt backups with AES-256-GCM

- **Date:** 2026-12-06
- **Status:** Accepted (implemented in #525, merged 2026-12-07 UTC)

## Context

A Yomu backup contains every preference store, including `source_<id>`
preferences and the `manga_reader` store, which hold source usernames,
passwords and tokens. Backups were plain JSON written to a user-chosen,
often shared, folder: any app with storage access, or anyone the file was
sent to, could read those credentials.

Separately, `android:allowBackup` was on with no rules, so Android's cloud
Auto Backup copied the same preference files and the WebView cookie
database (session cookies) to the user's cloud account.

## Decision

1. **Manual backups** are encrypted with a user password: PBKDF2-HMAC-SHA256
   (600 000 iterations, 16-byte random salt) derives a 256-bit key; the
   payload is encrypted with AES-256-GCM (12-byte random nonce, 128-bit tag).
2. **Automatic backups** cannot prompt, so they are encrypted with a
   non-exportable AES-256 key in the Android Keystore
   (`yomu_automatic_backup_v1`). They restore only on the same installation;
   the Settings screen says so and points to password backups for moving
   devices.
3. The file is a versioned JSON **envelope** (`yomuEncryptedBackup: 1`) whose
   header is the GCM additional authenticated data, so header tampering (for
   example lowering the iteration count) fails authentication.
4. **Legacy** plain-JSON backups remain restorable; the app warns that they
   are unencrypted. Nothing is silently re-written.
5. The iteration count is read from the header but accepted only within
   100 000 – 10 000 000, so a crafted file cannot make the app do no work
   or hang.
6. Every new backup is decrypted and fully validated before it replaces an
   older one.
7. **Android Auto Backup** is disabled for cloud upload
   (`allowBackup="false"`, `fullBackupContent` excludes everything,
   `dataExtractionRules` cloud-backup excludes every domain). Credentials
   cannot be separated from settings by file name, and the Keystore key
   used for automatic backups would not survive a cloud restore anyway.
   Device-to-device transfer (Android 12+) is still allowed, minus WebView
   caches.

## Alternatives considered

- **Exclude only credential files from Auto Backup:** not possible —
  credentials and ordinary settings share `manga_reader`.
- **Argon2id/scrypt:** stronger against GPUs, but not in the Android
  platform; a native dependency is a larger risk for a backup format that
  must be readable for years. PBKDF2 at 600 000 iterations follows current
  OWASP guidance and the envelope records the KDF so it can change later.
- **Keystore-only for all backups:** backups would be useless after a lost
  or reset phone, which is the main reason to have them.
- **Strip credentials from backups:** simpler but loses data users expect a
  restore to bring back.

## Consequences

- A forgotten password means the manual backup cannot be restored. There is
  no recovery path by design.
- Automatic backups do not help after a factory reset or on a new phone.
- Cloud Auto Backup no longer restores Yomu settings after reinstall;
  users must use a Yomu backup file.
- Older Yomu versions cannot read encrypted backups.

## Risks

- Keystore keys can be invalidated by some OEM firmware on lock-screen
  changes; automatic backups would then become unreadable (detected and
  reported by the archive audit, not silently ignored).
- PBKDF2 on low-end devices takes around a second per backup operation.

## References

- NIST SP 800-38D (GCM); RFC 8018 (PBKDF2); RFC 7914 §11 test vectors used
  in `BackupEnvelopeTest`.
- OWASP Password Storage Cheat Sheet (PBKDF2-HMAC-SHA256 iterations).
- Android: *Back up user data with Auto Backup*; `dataExtractionRules`.
- Code: `BackupEnvelope.kt`, `BackupDeviceKey.kt`, `Backup.kt`,
  `res/xml/data_extraction_rules.xml`, `res/xml/backup_rules.xml`.
