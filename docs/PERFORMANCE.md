# Performance

What has been measured, how to measure it again, and the comparison with
[Mihon](https://github.com/mihonapp/mihon) that drove the reader-cache and
preload work in [ADR 0015](adr/0015-bounded-reader-page-cache-and-chapter-preload.md).

Numbers here come from the procedures below. A number without a procedure,
or a claim without a number, does not belong in this file.

## Cold start

### Procedure

`am start -W` on a cold process, 15 runs per build, after one unmeasured first
launch. The script uninstalls, installs, launches once, then repeats
`force-stop` → `am start -W -n com.mangareader.app/.MainActivity` and records
`TotalTime`. The *seeded* variant first fills `cache/pages` with 200 chapter
folders of 30 files each (6 000 files), all dated 2020, through `run-as`, so
the startup prune has the most work it can plausibly get.

```bash
adb shell am force-stop com.mangareader.app
adb shell am start -W -n com.mangareader.app/.MainActivity | grep TotalTime
```

### Results (2026-12-14)

`TotalTime` in milliseconds, 15 runs each:

| Build | Cache | Median | Mean | p90 | Min | Max | SD |
|---|---|---|---|---|---|---|---|
| `main` | empty | 2284 | 2277 | 2389 | 2062 | 2514 | 118 |
| ADR 0015 | empty | 2239 | 2211 | 2270 | 1865 | 2302 | 103 |
| `main` | seeded | 2111 | 2140 | 2220 | 2043 | 2369 | 90 |
| ADR 0015 | seeded | 2102 | 2114 | 2163 | 2057 | 2195 | 43 |

No measurable startup cost from the background prune: every difference is
within one standard deviation. The seeded rounds are faster for both builds
because they ran later on a warmer emulator, not because of the seed. After the
ADR 0015 seeded round, `cache/pages` held no folders: the startup prune had
removed all 200 expired seed folders in the real app.

Seeding is a tarball built on the host with 2020 mtimes, pushed to
`/data/local/tmp/seed.tar` and extracted with `run-as … tar xf` (1.6 s);
creating 6 000 files one shell command at a time took minutes per run.

Environment: API 31 x86_64 emulator (`default` image, SwiftShader GPU, KVM),
debug APKs built from `main` at `528ae3b` and from the ADR 0015 branch.
Debug APKs are debuggable and have no baseline profile, so absolute times are
far above a release build on a phone; only the comparison is meaningful.

### Results after the cache-lifecycle remediation (2026-12-16)

Same procedure, with one change: the *seeded* variant re-extracts the seed
before **every** measured launch (outside the timed window), so every launch
has the full prune workload. Builds: `0ac3738` (this branch's first version
merged with `main`) and the remediation with leases and the deferred first
prune. Rounds alternated between builds (seeded: 2 × 15 per build) to
control for emulator drift. `TotalTime` in ms:

| Build | Cache | Runs | Median | Mean | p90 | Min | Max | SD |
|---|---|---|---|---|---|---|---|---|
| `0ac3738` | empty | 15 | 2072 | 2097 | 2245 | 1979 | 2290 | 87 |
| remediation | empty | 15 | 2246 | 2241 | 2428 | 1732 | 2536 | 190 |
| `0ac3738` | seeded | 30 | 2356 | 2398 | 2643 | 1984 | 2760 | 179 |
| remediation | seeded | 30 | 2178 | 2176 | 2265 | 1958 | 2669 | 142 |

No measurable change: the two conditions moved by about the same amount in
opposite directions, within this emulator's run-to-run swing (≈ ±180 ms
between identical rounds). Absolute times are higher than on 2026-12-14
because the emulator image and host load differ; compare within a table only.

An intermediate version that started the first prune immediately (as the
first version did) measured a consistently wider tail on seeded starts in two
rounds run in opposite orders (p90 3471 and 3071 ms, max 3707 and 4749 ms,
SD 577 and 641, against SD 176 and 246 for `91d1fba`): the scan does more
file operations than before (recursive accounting, a tombstone rename per
folder) and competed with startup for storage. The first prune is therefore
deferred by 10 s; it never ran inside the measured window above.

**Prune duration** (from the prune's own log line, seeded cache of 200
folders / 6 000 files / 24.6 MB, all expired, on the prune thread): 15 runs
with the immediate prune, median 1422 ms (603–2060 ms); with the deferred
prune, one verification run: 1018 ms, fired 10.0 s after the activity was
displayed, 200 of 200 folders removed, nothing failed.

## Library first render

### Device diagnostic (2026-12-17)

A cold-start report from a device with 8,378 entries in
`manga_reader.xml` (4.6 MiB) measured:

| Operation | Duration | Start offset |
|---|---:|---:|
| Theme preferences load | 689 ms | +514 ms |
| Library JSON parse | 243 ms | +2233 ms |
| Downloaded series IDs | 14,804 ms | +2636 ms |
| Series index parse | 102 ms | +17,441 ms |

The largest string values were `library_json` (1.4 MiB),
`series_index_json` (601.5 KiB), `category_assign_json` (397.3 KiB),
`source_names` (127.9 KiB), and `source_nsfw` (102.2 KiB).
The preferences file contained 8,338 non-string values as well as 40 strings.
The reported `Prefs first read` duration was 0 ms because the first measured
call happened after the theme load had already initialized the same
SharedPreferences file; it is not evidence that the XML load was free.

The 14.8 s operation was the cold `DownloadIndex.seriesIds()` validation:
each indexed chapter is resolved and its completion marker and page files
are inspected, including reading image prefixes through
`isUsableReaderPage`. The original library derived-state producer awaited
that scan before publishing any groups, although the ordinary unfiltered grid
only needs those IDs for optional download badges.

The library now computes downloaded IDs in an independent background state.
When the Downloaded filter is off, the grid can render without waiting for
deep page validation; download badges are filled or corrected when the
verified result arrives. When the user explicitly enables the Downloaded
filter, arrangement still waits for verified IDs. Offline integrity checks
and the download index's self-healing behavior are unchanged.

This removes the scan from the first-render critical path; it does not claim
to make the 14.8 s validation itself faster. Re-run Startup timings and
measure first visible grid latency on the same device before claiming a
before/after improvement. The 689 ms SharedPreferences initialization remains
a separate startup cost and should be investigated independently.

## Comparison with Mihon

Mihon (Apache-2.0) was read as a reference at `2cf5477` (2026-12-12). No code
was copied. *Applicable* means the idea can be implemented on Yomu's own
structures.

| Area | Mihon | Yomu | Verdict |
|---|---|---|---|
| Streamed page cache | TTL disk cache (1 day), optional clear on launch | Unbounded `cacheDir/pages` until this change | **Implemented** — size + age bound, ADR 0015 |
| Next-chapter preload | Page list of the next chapter once the current one loaded | None until this change | **Implemented** — page list + 3 pages near the end, ADR 0015 |
| Decoder concurrency | Coil 3 decoders limited to 3 | Coil 2 BitmapFactory limited to 4; AVIF decoder unbounded | **Implemented** for AVIF (2) |
| Coil fetcher concurrency | Limited to 8 (Coil 3 starts a thread per load otherwise) | Coil 2 awaits OkHttp asynchronously off the main thread, so OkHttp's dispatcher already bounds it | Not applicable |
| RGB_565 on low-RAM devices | `allowRgb565(isLowRamDevice)` | ARGB_8888 everywhere | Recommended next; visual change needs device review |
| Baseline profile | Dedicated `baseline-profile` module, startup profile generator | None of its own | Requires adaptation (macrobenchmark module, device generation) |
| Database | SQLDelight with indexes | SharedPreferences JSON with memoised parsing | Not recommended now: a storage rewrite, not a tuning change |
| HTTP client | Shared OkHttp, 5 MiB cache, 30 s connect/read, 2 min call | Same values and interceptor order | Parity |
| Page fetching | Per-page queue with priority | Batches of two, gap and connection recycling tuned against CDN 400s, priority re-evaluated per batch | Requires device validation (sliding window would cut head-of-line blocking) |
| Startup work | Lazy DI graph, deferred work | Theme only on the main thread; schedules, reconcile and prune on background threads; `StartupTimings` on-device | Parity |
| Crash capture | Crash activity + logcat | `CrashLog` installed in `attachBaseContext` | Parity |

## Reader page cache

Bounds are fixed in `ReaderPageCache`: 7 days, 512 MiB of unleased folders,
first prune 10 s after startup, later prunes on lease release no closer than
30 s apart. Folders leased by the open chapter, the preloaded chapter, a
running load or a running preload are never removed. The current size is
shown under Settings → Downloads → page cache, which also clears every
unleased folder.

Each prune logs one line when it removes something:

```bash
adb logcat -s ReaderPageCache:I
# ReaderPageCachePruneResult(scanned=…, bytesBefore=…, bytesAfter=…, removed=…, failed=…, keptLeased=…, durationMs=…)
```

## Not yet measured

Needs a phone with extensions installed and network access to real sources:

- reader opening latency, page and chapter-turn latency with and without
  preload;
- page-list memo hit rate (how often the preload finished in time) and how
  often the stale-URL refresh fires on real sources;
- memory peak and CPU while flipping quickly through AVIF galleries (the
  two-decode bound is verified by unit tests only);
- memory over a long reading session;
- the effect of the cache bound on cover-cache survival under storage pressure.
