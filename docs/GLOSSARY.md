# Glossary

Terms used in Yomu's code, documentation and pull requests. Where a term has a
narrower meaning here than in general use, the Yomu meaning is given.

| Term | Meaning in this project |
|---|---|
| **AAD** (additional authenticated data) | Data that AES-GCM authenticates but does not encrypt. Encrypted backups use the envelope header (version, protection, cipher, KDF parameters) as AAD, so changing any header field makes decryption fail. |
| **ADR** (architecture decision record) | A short dated document recording one significant decision, its alternatives and consequences. See [docs/adr](adr/README.md). |
| **AES-256-GCM** | Authenticated encryption used for backups: confidentiality plus a 128-bit tag that detects any modification. |
| **Aniyomi extension** | An external APK providing an *anime* source, loaded through `source-api` with ids prefixed `aniyomi:`. |
| **Android Keystore** | System-managed key storage. Keys created there cannot be exported from the device; Yomu uses one (`yomu_automatic_backup_v1`) to encrypt automatic backups. |
| **Auto Backup / device transfer** | Android's own copy of app data, either to the user's cloud account (`allowBackup`, `fullBackupContent`, `cloud-backup`) or directly to a new phone (`device-transfer`). Distinct from Yomu's own backup files. |
| **Automatic backup** | Yomu's scheduled backup file written by WorkManager into the storage location. Encrypted with the device Keystore key, so it restores only on the same installation. |
| **Backup envelope** | The versioned JSON wrapper around an encrypted backup (`yomuEncryptedBackup`, `protection`, `cipher`, `kdf`, `nonce`, `ciphertext`). Files without it are *legacy* (plain JSON) backups. |
| **Certificate fingerprint / signer** | SHA-256 of an APK's signing certificate (lowercase hex, no colons). It identifies who signed the APK; the APK's *file* hash identifies the exact bytes. |
| **Cleartext** | Unencrypted HTTP. Allowed for sources that need it. To a non-local host, Yomu refuses to send `Authorization`/`Proxy-Authorization` (the request fails) and removes `Cookie`/`Cookie2`; local-network hosts are exempt. See [ADR 0005](adr/0005-network-policy.md). |
| **Cloudflare clearance** | The `cf_clearance` cookie obtained by solving a challenge in the in-app WebView, then reused by OkHttp. |
| **Debug / preview / release / deviceTest** | Build types. *debug*: debuggable, R8-shrunk, the APK historically published. *preview*: same code and key but not debuggable. *release*: not minified, built only on manual request. *deviceTest*: not minified, used for instrumentation tests. See [ADR 0004](adr/0004-preview-and-release-builds.md). |
| **DIAGNOSTICS** | `BuildConfig` flag that enables user-visible diagnostics (for example the cover-failure overlay). Independent of `BuildConfig.DEBUG`. |
| **Extension** | An installed external APK that provides one or more sources. Runs inside Yomu's process with Yomu's permissions. |
| **Extension repository (repo)** | A user-added URL serving `index.min.json` (and optionally `repo.json`) listing extension APKs. |
| **Fast-forward (tag move)** | Moving a ref only to a descendant commit. The `latest` tag is moved this way only. |
| **Index signing** | A cryptographic signature over a repository index. **Yomu does not implement it**; it verifies APK signers and, when present, APK SHA-256 hashes instead. |
| **Instrumentation test** | A test that runs on a device or emulator (`app/src/androidTest`, `connectedDeviceTestAndroidTest`). |
| **KDF** | Key derivation function. Backups use PBKDF2-HMAC-SHA256 (600 000 iterations by default) to turn a password into an AES key. |
| **Least privilege** | Every job, token and component gets only the access its task needs; for CI see [ADR 0003](adr/0003-github-actions-security.md). |
| **Legacy backup** | A backup written before encryption (plain JSON). Still restorable, with a warning. |
| **Pin** | A fingerprint the app is told to trust in advance (`BuiltInExtensionRepos`). Pins are only added from verified signed artifacts, never typed in. |
| **R8 / ProGuard rules** | Android's shrinker/optimiser and its keep rules. Extensions call host classes by name, so rules must keep APIs that look unused. |
| **Required check** | A CI check branch protection requires before merge. For `main` this is `build`. |
| **source-api** | The vendored Tachiyomi/Mihon/Aniyomi compatibility module that extensions compile against. |
| **Tachiyomi / Mihon extension** | An external APK providing a *manga* source, ids prefixed `tachi:`. |
| **TOFU** (trust on first use) | Accepting the signer seen the first time and refusing a different one later. Yomu applies it per extension package and per repository. |
| **`latest` release / tag** | The rolling GitHub prerelease that a manual **Build APK** run with `publish` ticked publishes to, and the git tag it is attached to (moved fast-forward only). Pushes to `main` never publish. |
| **Manual publish** | Actions → Build APK → Run workflow on `main` with the `publish` input. The only way a release is published; refused for a version that is not newer than the published one. |
| **Local network host** | A host whose traffic stays on the user's network (loopback, private and link-local addresses, `.local`, `.lan`, `.home.arpa`, `.internal`, single-label names); exempt from the cleartext rules. |
| **DL badge snapshot** | In-memory set of verified series IDs for cover decoration, scoped to storage path and permission. Only matching index revisions are cache hits. |
| **First Library grid frame** | Elapsed time from process start through the first draw of a populated Library grid. Excludes empty placeholders and list mode. |
| **Download index record** | Durable source, series and chapter identity in `downloads_index.json`; a retained record does not prove its pages are currently readable. |
| **Verified offline chapter** | A chapter whose local page files and completion marker pass the integrity check. Only verified chapters are presented as available offline. |
| **Storage fallback** | App-internal storage used when a selected download folder cannot be opened for writing. Known saved paths in either root can still be checked for reading. |
| **Download storage audit** | On-demand physical inventory of known download roots, categorized by verified index binding, unlinked complete folders, incomplete/invalid folders, conflicts, and other or unreadable files. |
| **Unlinked complete folder** | A chapter-shaped directory that passes local integrity checks but has no unambiguous resolved source/series/chapter index binding. It is not automatically offered as a playable chapter. |
| **Refresh-local verification evidence** | Temporary results shared only within one Downloads refresh, never a persistent authorization to read or delete files. |
| **Download display snapshot** | Disposable, versioned cache of a previously verified list for immediate presentation, scoped to the configured storage and permission. Never authorizes reading or deletion. |
| **Index revision** | In-process mutation counter that prevents a refresh from publishing an actionable result after downloads or configured storage change. |
| **Single-flight refresh** | Concurrent requests for the same storage key and index revision share one active scan; replacement scans serialize behind outstanding filesystem work. |
| **Refresh freshness window** | Five-minute monotonic lifetime for reusing a successful in-process Downloads UI result with unchanged root availability and mutation revision; not proof of unchanged content. |
| **Root availability observation** | Lightweight configured-root readability/writability check distinguishing reconnects from ordinary foreground transitions without scanning pages. |
| **Stage-local scan progress** | Count of distinct checked chapter IDs or completed metadata units within a specific indexing stage; unknown totals have no percentage. |
| **Download recovery dry run** | Read-only comparison of complete unlinked folders against `downloads_index.json`, `download_paths.json`, and retained source-qualified chapter caches. Produces evidence-labelled proposals and ambiguity reasons without writing markers or changing downloads. |
| **Supplemental download owner evidence** | Read-only recovery evidence combining one unique persisted source-name match (when the source owner is missing), or an already unique path-index source owner, with one unique source-qualified Library series-title match to propose a missing path-index owner. It never repairs an index or writes a marker. |
| **Path-index owner diagnostic** | Read-only reason attached to an unresolved chapter mapping: invalid path, missing or duplicate source owner, or missing or duplicate source-qualified series owner. It explains an identity lookup failure without selecting an owner. |
| **Unresolved supplemental-owner reason** | Read-only explanation of why persisted SourceNames and source-qualified Library evidence did not produce one unique missing download path-index owner; it never chooses an owner or changes data. |
| **Tachiyomi marker URL identity** | Read-only comparison of the numeric source ID and chapter URL encoded in a Tachiyomi chapter marker with persisted SourceNames and source-qualified Library series IDs. The comparison is local, strict and never writes recovery data. |
| **Reader page cache** | `cacheDir/pages/<chapter hash>/`: images of chapters read online (not downloads). Kept within 512 MiB plus whatever is leased; unleased folders unused for 7 days go, then least-recently-used ones. Pruned in the background 10 s after startup and as leases are released. See [ADR 0015](adr/0015-bounded-reader-page-cache-and-chapter-preload.md). |
| **Page-cache lease** | Reference-counted, in-memory protection of one reader page-cache folder, held by the reader session (chapter on screen, preloaded chapter), a running load or a running preload. Closing it twice is harmless; a leased folder is never pruned or cleared. |
| **Next-chapter preload** | When a fully streamed online chapter whose pages are all usable images is within its last 5 pages, the next chapter's page list and first 3 images are fetched into the reader page cache. Best effort; never shown as an error. |
| **Page-list memo** | Process-wide store (15 minutes, 4 entries, single use) of page lists fetched by the preload, consumed by the next reader open of that chapter. Only non-empty, valid lists whose leading pages all arrived are stored. Downloads never use it. |
| **Stale image URL refresh** | After an HTTP 403/410 for a page image: one re-resolution through `getImageUrl`, or one page-list refresh per load reused only when the lists provably align, then one retry. |
