# ADR 0015: Bound the reader page cache and preload the next chapter

- **Date:** 2026-12-14
- **Status:** Proposed

## Context

Chapters read online are streamed by `TachiyomiPageLoader` into
`cacheDir/pages/<chapter hash>/`. Two problems were found while comparing
Yomu's reader pipeline with Mihon's (`mihon.data.cache.ChapterCache`):

1. **The page cache was unbounded.** Nothing removed a folder except the manual
   "clear page cache" setting. Android trims an app's cache only under storage
   pressure, and then removes the oldest files across the whole cache
   directory, so an oversized page cache also costs the Coil cover cache and
   the 5 MiB HTTP cache. Mihon keeps streamed images in a TTL disk cache
   (one day) and can clear it on launch.
2. **Turning to the next online chapter started from nothing.** Opening it
   costs a page-list request to the source, then the first image, before
   anything is drawn. Mihon preloads the next chapter as the reader nears the
   end of the current one.

Mihon is Apache-2.0 and Yomu has no license file, so no Mihon code is copied;
the ideas are implemented independently on Yomu's own structures.

## Decision

**Bounded page cache with leases (`ReaderPageCache`).**

- *Leases.* Whoever reads or writes a chapter folder holds a
  reference-counted, idempotently closable lease on it: the reader session
  for the chapter on screen (from open until another chapter opens or the
  reader closes) and for the chapter it preloaded (until that is opened or
  abandoned); `TachiyomiPageLoader` for the duration of a load; the preloader
  for the duration of a preload. All in `try/finally`. A leased folder is
  never removed. When the last lease on a folder closes, the folder becomes
  evictable and is stamped as just used. Leases are in memory only, so
  nothing survives the process.
- *Pruning.* On one low-priority background thread, 10 s after startup and
  whenever a folder's last lease is released, a load finishes or a preload
  ends. Requests are coalesced (a burst is one scan) and scans are at least
  30 s apart. The first scan is deferred because, even off the main thread,
  a scan that ran at once widened the cold-start tail on the emulator. Policy (`planReaderPageCachePrune`, pure and deterministic):
  an unleased folder unused for more than **7 days** is removed; if the
  remainder exceeds **512 MiB**, least-recently-used unleased folders are
  removed (ties by name) until it fits. Leased bytes count towards the
  total but leased folders are never chosen, so the cache exceeds the budget
  only by what is open right now. There is no "recently used" exemption:
  recency only decides the order, so it cannot defeat the budget.
- *Accounting.* Every file below a folder counts, nested folders included;
  "last used" is the newest mtime of the folder and its files. Files or
  folders that vanish mid-scan simply stop counting.
- *Deletion.* The lease re-check and a rename of the folder to a
  `.trash-*` tombstone are one critical section with lease acquisition; the
  recursive delete runs outside it. A lease taken just before keeps the
  folder; one taken just after finds no folder and the loader recreates it.
  A failed rename or delete is logged and retried by the next prune, which
  first removes leftover tombstones (e.g. from a killed process).
- *Manual clear.* "Clear page cache" removes every unleased folder through
  the same path, instead of deleting `cacheDir/pages` from under an open
  chapter or a running transfer.
- Nothing on the main thread touches the filesystem: taking or releasing a
  lease is a map update; stamping and scanning happen on the prune thread.

**Next-chapter preload.** The reader asks for a preload when the current
chapter has finished streaming, the reader is within its last **5** pages
(`shouldPreloadNextChapter`), a next chapter exists, *and* every page slot of
the current chapter holds a usable image (`isChapterReadyForPreload`, run on
IO, re-run when the slots change after a retry). The session ignores the
request if it has moved on (another chapter on screen, a load in progress)
and preloads at most once per opened chapter; opening a chapter, retrying a
page or closing the reader cancels it, and a preload interrupted before it
finished may run again. For Tachiyomi sources the preload fetches the page
list and downloads the first **3** images into the page cache. The page list
is memoized (process-wide, **15 minutes**, 4 entries, single use) only if it
is usable (`isMemoizablePageList`: non-empty, within the 2 000-page cap, no
null entries, every page names an image or a page to resolve one from), every
leading page arrived, and the preload was not cancelled. A reader load that
fetched its own list, or finished, drops any memo entry for its chapter.
Offline (complete) chapters and non-Tachiyomi sources are not preloaded.

**Stale image URLs.** A page that fails with **HTTP 403 or 410** gets one
refresh, then one retry that does not spend a transient attempt:

- if this app resolved the page's image URL with `getImageUrl` (the source
  lists reader pages), it is resolved again through the same API;
- otherwise the page list is fetched again, at most once per load, and the
  fresh page replaces the stale one only if `pageListsAlign` proves the lists
  are the same pages in the same order (distinct page URLs, else distinct
  image file names; never just the index). Otherwise the page fails with its
  original error, as before.

Images are still fetched by the extension's own `getImage`, so its
`imageRequest` override, headers, cookies and interceptors (Cloudflare
included) apply unchanged. 401 (authentication), 404 and 400 are not
refreshed; 400 is still never retried. 408/425/429/5xx keep their three
attempts with backoff. The worst case per page is one extra request.

**Concurrent writers.** A transfer writes to a unique temporary file
(`NNNN.<random>.part`) in the destination folder, validates it and publishes
it with an atomic rename; the response body is closed on every path,
including failure to create the temporary file, and the temporary file is
always removed. Copying checks for cancellation between chunks. Transfers of
the same destination file are serialized process-wide, so a reader and a
preload asking for one page download it once and the second finds the
first's file. A failed rename is accepted only if a valid file is already
there; an existing valid page is never deleted by an invalid response.
Temporary page files untouched for 15 minutes (a killed process) are removed
when a load next opens the folder. `.part` names were already ignored by
offline inspection and repair.

**AVIF decoding is bounded** to two concurrent decodes process-wide
(`AvifDecodeGate`). Waiting suspends and is cancellable; the permit is
returned however the decode ends; decoding runs on the IO dispatcher. Coil
closes the decoder's source itself. RGB_565 is a separate decision.

**Download strategy unchanged.** Two pages per batch, the inter-batch gap,
connection recycling, visible-page priority and the retry policy are as
before, apart from the bounded stale-URL refresh above.

## Alternatives considered

- **Copy Mihon's `TtlDiskCache`/`ChapterCache`.** Rejected: licence
  attribution would be needed, and it keys images by URL in a separate
  directory, which would bypass Yomu's per-chapter folders, page validation,
  retry and "clear page cache" accounting.
- **A one-day TTL like Mihon.** Rejected as the default: Yomu users re-open
  chapters across days, and the size budget already prevents unbounded growth.
- **Clear the whole cache on launch.** Simple, but throws away a chapter the
  user is about to resume.
- **Prune once per process at startup (the first version of this change).**
  Folders opened during the process were protected until it died, so a long
  session made the budget ineffective. Pruning now follows lease releases,
  coalesced and rate-limited, so the extra I/O is one scan per burst.
- **A permanent "opened in this process" set, or a one-hour recency
  guard.** Both let recently read chapters defeat the budget; leases protect
  exactly what is in use, and recency only orders eviction.
- **Retry every 403 as transient.** A 403 is as often hotlink protection or a
  Cloudflare block as an expired signature; retrying it three times with
  backoff wastes requests and time. One bounded refresh covers expiry.
- **Reuse a refreshed page list by index.** A source that reorders or
  re-paginates would show the wrong image under the right page number.
- **Preload the whole next chapter.** Doubles the source traffic for readers
  who stop at the end of a chapter; three pages hide the visible latency.
- **Preload as soon as a chapter opens.** Costs a page-list request even when
  the reader leaves after one page.
- **Sliding-window page fetching instead of batches of two.** Would reduce
  head-of-line blocking, but the batch shape, the gap between batches and the
  connection recycling were tuned against real CDN 400 errors (see the
  history of `TachiyomiPageLoader`). Deferred until it can be validated
  against those sources on a device.

## Consequences

- The page cache stays within 512 MiB plus whatever is open right now, during
  long sessions as well as across restarts; folders older than a week
  disappear. A background prune of 200 chapter folders (6 000 files) took
  0.6–2.4 s on the emulator, off the main thread (docs/PERFORMANCE.md).
- Online chapter turns start with the page list and first pages ready, when
  the preload finished in time and the current chapter was complete.
- Each chapter read to its end costs one extra page-list request and up to
  three image requests for the next chapter, even if it is never opened.
- A page with an expired signed URL costs one extra request (two-step
  sources) or one page-list request per load (direct sources) instead of
  failing; a source whose pages cannot be told apart still fails such a page
  and needs a manual retry, which fetches a fresh list.

## Risks

- Behaviour against real sources (CDN rate limits, signed URLs) has not been
  observed on a device with extensions installed; see
  [docs/PERFORMANCE.md](../PERFORMANCE.md) for what was and was not measured.
- A source whose `getPageList` has side effects (marking a chapter read on
  the site) would see that call earlier than before.
- The 512 MiB and 7-day values are fixed, not user settings.
- A source that answers an expired URL with something other than 403/410
  (some answer 400) is not refreshed; the reader's manual retry, which
  fetches a fresh page list, is the recovery.
- The stale-URL refresh, preload hit rate and AVIF memory have been tested
  against fakes and an emulator only, not against real extension sources.

## References

- `app/src/main/java/com/mangareader/app/ReaderPageCache.kt`
- `app/src/main/java/com/mangareader/app/ReaderChapterPreload.kt`
- `app/src/main/java/com/mangareader/app/ReaderPageFetch.kt`
- `TachiyomiPageLoader.preloadLeadingPages`, `ReaderSessionState.preloadNext`
- `AvifPageDecoder`, `AvifDecodeGate`
- Mihon `app/src/main/java/mihon/data/cache/ChapterCache.kt` (reference only)
