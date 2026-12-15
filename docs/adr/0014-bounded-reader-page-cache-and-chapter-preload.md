# ADR 0014: Bound the reader page cache and preload the next chapter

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

**Bounded page cache (`ReaderPageCache`).** Once per process, on a
low-priority background thread at startup, prune `cacheDir/pages`:

- a folder unused for more than **7 days** is removed;
- if the remainder exceeds **512 MiB**, least-recently-used folders are
  removed until it fits;
- a folder used in the last **hour**, or opened by the reader or preloader in
  this process, is never removed, even if the budget cannot then be met.

"Used" is the folder's mtime, which the loader refreshes (`markUsed`) every
time it opens the folder, because reading a file does not change any mtime.
Deletion re-checks the in-use set under a lock, so a chapter the reader opens
while the prune runs is never removed. Whole folders are removed, never single
pages. The policy is the pure function `planReaderPageCachePrune`.

**Next-chapter preload.** When the current chapter has finished streaming and
the reader is within its last **5** pages (`shouldPreloadNextChapter`), the
session asks the source to `preloadChapter(next)`. For Tachiyomi sources that
fetches the page list, keeps it in a process-wide memo for **15 minutes**, and
downloads the first **3** images into the ordinary page cache. Opening that
chapter takes the memoized page list (once) and finds the images already
cached. The preload runs at most once per opened chapter, is cancelled by
opening another chapter or closing the reader, and failures are logged, not
shown: the real load reports any error where the reader is looking. Offline
(complete) chapters and non-Tachiyomi sources are not preloaded.

**Concurrent writers.** Page transfers now write to a unique temporary file
(`File.createTempFile("NNNN.", ".part")`) and publish with an atomic rename,
so a preload and a reader fetching the same page cannot interleave into one
`.part` file. Names ending in `.part` were already ignored by offline
inspection and repair.

**AVIF decoding is bounded** to two concurrent decodes. `AvifPageDecoder`
holds the whole compressed file and the full native output at once, and was
the only decoder in the image pipeline without a concurrency limit (Coil
limits its own BitmapFactory decoder to four).

## Alternatives considered

- **Copy Mihon's `TtlDiskCache`/`ChapterCache`.** Rejected: licence
  attribution would be needed, and it keys images by URL in a separate
  directory, which would bypass Yomu's per-chapter folders, page validation,
  retry and "clear page cache" accounting.
- **A one-day TTL like Mihon.** Rejected as the default: Yomu users re-open
  chapters across days, and the size budget already prevents unbounded growth.
- **Clear the whole cache on launch.** Simple, but throws away a chapter the
  user is about to resume.
- **Prune continuously (after every chapter).** More I/O on the reading path
  for no practical gain over a per-process prune bounded by the budget.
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

- The page cache stays within roughly 512 MiB plus whatever was used in the
  last hour; folders older than a week disappear.
- Online chapter turns start with the page list and first pages ready, when
  the preload finished in time.
- Each chapter read to its end costs one extra page-list request and up to
  three image requests for the next chapter, even if it is never opened.
- A memoized page list can be up to 15 minutes old; a source with
  shorter-lived signed URLs falls back to the normal per-page retry, which
  re-resolves URLs as before.

## Risks

- Behaviour against real sources (CDN rate limits, signed URLs) has not been
  observed on a device with extensions installed; see
  [docs/PERFORMANCE.md](../PERFORMANCE.md) for what was and was not measured.
- A source whose `getPageList` has side effects (marking a chapter read on
  the site) would see that call earlier than before.
- The 512 MiB and 7-day values are fixed, not user settings.

## References

- `app/src/main/java/com/mangareader/app/ReaderPageCache.kt`
- `app/src/main/java/com/mangareader/app/ReaderChapterPreload.kt`
- `TachiyomiPageLoader.preloadLeadingPages`, `ReaderSessionState.preloadNext`
- `AvifPageDecoder`
- Mihon `app/src/main/java/mihon/data/cache/ChapterCache.kt` (reference only)
