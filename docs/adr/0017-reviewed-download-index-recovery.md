# 0017. Apply reviewed download links in stages

- Status: Proposed
- Date: 2026-12-19

## Context

A dry run can find complete offline chapters that already have a chapter marker and
an exact mapped path but no usable record in `downloads_index.json`. A diagnostic
match alone does not authorize an edit. The ordinary rescan does not accept a
reviewed allowlist and can attempt legacy reconciliation outside it.

## Decision

Import the original TXT from local device storage and require the reviewed SHA-256
before accepting its exact-marker rows. Independently verify ownership, the
canonical destination that the resolver uses, marker uniqueness and offline files
across known roots. Keep unresolved rows out of the write set. Pause the queue
and ordinary reconciliation before making a verified, password-encrypted export
of both indexes. Require a fresh settings backup using the existing backup screen.

Show a one-row preview before the pilot write. Write a private, checksummed journal
before replacing `downloads_index.json` using its existing `AtomicFile` writer.
Run a fresh read-only audit and open a saved pilot page without changing progress.
The remaining rows require a separate preview and confirmation. Never persist a
source/series path mapping, alias, marker, page, or a new Library entry from this
flow. Keep the TXT and user data out of source control and logs.

Count exact existing records without rewriting them. For a populated field that
conflicts, stale input, different destination, or unreadable storage, stop without
applying the proposal. Retain a verified before-copy. Later undo may reverse only
journaled rows whose recorded after-value still matches the current value. Leave
unrelated records in place.

## Alternatives considered

- Ordinary Rescan identities: not scoped to the allowlist.
- Hand editing app-private JSON: no equivalent validation, lock, preview or journal.
- Adding global path owners: changes identity evidence for off-list rows.

## Consequences

The private journal and user-controlled encrypted export cost storage. Rehashing
saved pages and markers deliberately takes longer than the normal Downloads view.
The recovery screen does not replace ordinary reconciliation or offline repair.

## Risks

Test synthetic fixtures and Android AtomicFile behavior before device use. If a
journal or live file cannot be verified, keep maintenance in place and inspect the
journal; do not reset the index or rerun legacy reconciliation to clear the error.

## References

- [Download path index resilience](../DOWNLOAD_PATH_INDEX_RECOVERY.md)
- [ADR 0009: read-only dry run](0009-read-only-download-recovery-dry-run.md)
- [ADR 0014: narrowly scoped marker URL evidence](0014-use-verified-tachiyomi-marker-urls.md)
