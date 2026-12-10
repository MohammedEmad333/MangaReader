package com.mangareader.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadDisplaySnapshotTest {
    private val storage = DownloadStorageKey("/storage/Yomu", true)
    private val now = 200_000_000L
    private val sample = DownloadDisplaySnapshot(
        storage, now - 1000,
        listOf(DownloadedSeries("source", "series", "Title", "", listOf(DownloadedChapter("id", "One")), 123L)),
    )

    @Test fun preservesDisplaySnapshotWithoutUsingItAsIndexMetadata() {
        val encoded = DownloadDisplaySnapshotCodec.encode(sample)
        assertEquals(sample, DownloadDisplaySnapshotCodec.decode(encoded, storage, now))
        assertNull(DownloadDisplaySnapshotCodec.decode(encoded, storage.copy(allowed = false), now))
        assertNull(DownloadDisplaySnapshotCodec.decode(encoded, storage.copy(path = "/other"), now))
    }

    @Test fun rejectsCorruptionFutureAndExpiredSnapshots() {
        assertNull(DownloadDisplaySnapshotCodec.decode("{", storage, now))
        for (time in listOf(now + 1, now - 86_400_001L)) {
            val raw = DownloadDisplaySnapshotCodec.encode(sample.copy(capturedAt = time))
            assertNull(DownloadDisplaySnapshotCodec.decode(raw, storage, now))
        }
        val duplicates = sample.copy(items = sample.items + sample.items)
        assertNull(DownloadDisplaySnapshotCodec.decode(
            DownloadDisplaySnapshotCodec.encode(duplicates), storage, now,
        ))
    }
}
