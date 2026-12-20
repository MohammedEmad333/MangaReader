# Manga download formats

In Downloads settings, turn on **Save new manga downloads as CBZ** to store new
chapters as archives. The setting is off by default. The choice is saved when a
chapter is queued, so switching it does not change the current queue, a paused
transfer, existing downloads, or anime downloads. Existing page directories
remain readable and keep their per-page repair. Nothing is converted.

A CBZ chapter has the same chapter directory and identity as a page-folder
chapter. Numbered images with their actual extensions are stored in `chapter.cbz`
without recompressing the images. Downloads can keep and resume staged pages
until the archive is written and verified; allow temporary free space for a
second copy of the current chapter. If a completed CBZ is damaged, delete that
chapter's download from its series page and download it again. The per-page
repair action does not modify CBZs.

Opening a saved chapter reads that chapter only. Images needed by the reader are
stored in the evictable page cache; clearing it does not remove the archive.
The Downloads index checks archive layout and file evidence; the explicit
storage audit and the reader check the archived page data as well. This means a
background index may list an archive whose damaged payload is only caught on
open or by the audit.
