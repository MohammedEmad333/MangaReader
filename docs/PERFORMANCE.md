# Performance

What has been measured, how to measure it again, and the comparison with
[Mihon](https://github.com/mihonapp/mihon) that drove the reader-cache and
preload work in [ADR 0014](adr/0014-bounded-reader-page-cache-and-chapter-preload.md).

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
| ADR 0014 | empty | 2239 | 2211 | 2270 | 1865 | 2302 | 103 |
| `main` | seeded | 2111 | 2140 | 2220 | 2043 | 2369 | 90 |
| ADR 0014 | seeded | 2102 | 2114 | 2163 | 2057 | 2195 | 43 |

No measurable startup cost from the background prune: every difference is
within one standard deviation. The seeded rounds are faster for both builds
because they ran later on a warmer emulator, not because of the seed. After the
ADR 0014 seeded round, `cache/pages` held no folders: the startup prune had
removed all 200 expired seed folders in the real app.

Seeding is a tarball built on the host with 2020 mtimes, pushed to
`/data/local/tmp/seed.tar` and extracted with `run-as … tar xf` (1.6 s);
creating 6 000 files one shell command at a time took minutes per run.

Environment: API 31 x86_64 emulator (`default` image, SwiftShader GPU, KVM),
debug APKs built from `main` at `528ae3b` and from the ADR 0014 branch.
Debug APKs are debuggable and have no baseline profile, so absolute times are
far above a release build on a phone; only the comparison is meaningful.

## Comparison with Mihon

Mihon (Apache-2.0) was read as a reference at `2cf5477` (2026-12-12). No code
was copied. *Applicable* means the idea can be implemented on Yomu's own
structures.

| Area | Mihon | Yomu | Verdict |
|---|---|---|---|
| Streamed page cache | TTL disk cache (1 day), optional clear on launch | Unbounded `cacheDir/pages` until this change | **Implemented** — size + age bound, ADR 0014 |
| Next-chapter preload | Page list of the next chapter once the current one loaded | None until this change | **Implemented** — page list + 3 pages near the end, ADR 0014 |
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

Bounds are fixed in `ReaderPageCache`: 7 days, 512 MiB, one-hour guard. The
current size is shown under Settings → Downloads → page cache, which also
clears it.

## Not yet measured

Needs a phone with extensions installed and network access to real sources:

- chapter-turn latency with and without preload;
- page-list memo hit rate (how often the preload finished in time);
- memory peak while flipping quickly through AVIF galleries;
- the effect of the cache bound on cover-cache survival under storage pressure.
