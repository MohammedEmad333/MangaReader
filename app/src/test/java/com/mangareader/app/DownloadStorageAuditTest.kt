package com.mangareader.app

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadStorageAuditTest {
    private fun chapter(root: File, path: String, id: String?, complete: Boolean): File =
        File(root, path).apply {
            mkdirs()
            File(this, "0000").writeBytes(byteArrayOf(1, 2, 3))
            if (complete) File(this, ".complete").writeText("1")
            if (id != null) File(this, ".chapterid").writeText(id)
        }

    @Test fun reportsPhysicalBytesAndDistinguishesMissingIdentityFromInvalidPages() {
        val base = Files.createTempDirectory("storage-inventory").toFile()
        try {
            val root = File(base, "downloads").apply { mkdirs() }
            val linked = chapter(root, "Source/Series/Linked", "linked", true)
            chapter(root, "Source/Series/Unlinked", "unlinked", true)
            chapter(root, "Source/Series/Partial", "partial", false)
            chapter(root, "Source/Series/Copy", "linked", true)
            File(root, "other.txt").writeText("other")
            val before = root.walkTopDown().filter { it.isFile }
                .associate { it.relativeTo(root).path to it.readBytes().toList() }
            val result = auditDownloadStorage(
                listOf(DownloadAuditRoot(root), DownloadAuditRoot(root)),
                listOf(
                    DownloadAuditBinding("linked", "linked", linked),
                    DownloadAuditBinding("absent", "absent", File(root, "missing")),
                ),
            )
            assertEquals(1, result.count(DownloadAuditKind.INDEXED_COMPLETE))
            assertEquals(1, result.count(DownloadAuditKind.COMPLETE_UNLINKED))
            assertEquals(1, result.count(DownloadAuditKind.INCOMPLETE))
            assertEquals(1, result.count(DownloadAuditKind.CONFLICT))
            assertEquals(1, result.count(DownloadAuditKind.OTHER))
            assertEquals(1, result.unmatchedRecords)
            assertEquals(before.size, result.totalFiles)
            assertEquals(before.values.sumOf { it.size.toLong() }, result.totalBytes)
            assertEquals(result.totalBytes, result.roots.single().bytes)
            assertEquals(result.totalFiles, result.roots.single().files)
            assertEquals(before, root.walkTopDown().filter { it.isFile }
                .associate { it.relativeTo(root).path to it.readBytes().toList() })
        } finally {
            base.deleteRecursively()
        }
    }

    @Test fun conflictingOwnersAndAbsentRootsAreNotMarkedVerified() {
        val base = Files.createTempDirectory("storage-conflict").toFile()
        try {
            val root = File(base, "downloads")
            val folder = chapter(root, "Source/Series/Chapter", "actual", true)
            val result = auditDownloadStorage(
                listOf(DownloadAuditRoot(root), DownloadAuditRoot(File(base, "absent"))),
                listOf(DownloadAuditBinding("wrong", "wrong", folder)),
                selectedUnavailable = true,
            )
            assertEquals(1, result.count(DownloadAuditKind.CONFLICT))
            assertEquals(1, result.unmatchedRecords)
            assertTrue(result.selectedUnavailable)
            assertTrue(result.roots.any { !it.accessible })
            assertEquals(0, result.count(DownloadAuditKind.INDEXED_COMPLETE))
        } finally {
            base.deleteRecursively()
        }
    }

    @Test fun damagedIndexDoesNotPreventPhysicalInventoryOrEstablishOwnership() {
        val root = Files.createTempDirectory("storage-no-index").toFile()
        try {
            val folder = chapter(root, "Source/Series/Chapter", "known", true)
            val result = auditDownloadStorage(
                listOf(DownloadAuditRoot(root)),
                listOf(DownloadAuditBinding("known", "known", folder)),
                indexReadable = false,
            )
            assertFalse(result.indexReadable)
            assertEquals(0, result.count(DownloadAuditKind.INDEXED_COMPLETE))
            assertEquals(1, result.count(DownloadAuditKind.COMPLETE_UNLINKED))
            assertEquals(root.walkTopDown().filter { it.isFile }.sumOf { it.length() }, result.totalBytes)
            assertTrue(File(folder, ".chapterid").isFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun physicalInventoryDoesNotRequirePathBindings() {
        val root = Files.createTempDirectory("audit-without-paths").toFile()
        try {
            val folder = chapter(root, "Source/Series/Chapter", "id", true)
            val result = auditDownloadStorage(
                listOf(DownloadAuditRoot(root)),
                listOf(DownloadAuditBinding("id", "id", folder)),
                bindingsAvailable = false,
            )
            assertTrue(result.indexReadable)
            assertFalse(result.bindingsAvailable)
            assertEquals(0, result.count(DownloadAuditKind.INDEXED_COMPLETE))
            assertEquals(1, result.count(DownloadAuditKind.COMPLETE_UNLINKED))
            assertEquals(root.walkTopDown().filter { it.isFile }.sumOf { it.length() }, result.totalBytes)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun plainTextExportIncludesEveryFolderRootAndClassification() {
        val base = Files.createTempDirectory("storage-audit-export").toFile()
        try {
            val folders = (0 until 306).map { index ->
                DownloadAuditFolder(
                    path = File(base, "Source/Series/Chapter-$index").absolutePath,
                    kind = if (index == 305) DownloadAuditKind.COMPLETE_UNLINKED
                        else DownloadAuditKind.INDEXED_COMPLETE,
                    bytes = index.toLong() + 1,
                    files = 3,
                    detail = "3 verified pages",
                )
            }
            val audit = DownloadStorageAudit(
                roots = listOf(
                    DownloadAuditRootResult(base.absolutePath, true, 1234, 918),
                    DownloadAuditRootResult("/missing", false),
                ),
                folders = folders,
                unmatchedRecords = 6,
                selectedUnavailable = false,
            )
            val report = audit.toPlainText()
            assertTrue(report.contains("Total:"))
            assertTrue(report.contains("Index records not verified: 6"))
            assertTrue(report.contains("All observed folders and paths (306)"))
            assertTrue(report.contains("Chapter-0"))
            assertTrue(report.contains("Chapter-305"))
            assertTrue(report.contains("/missing"))
            assertTrue(report.contains("Complete, no verified index binding"))
            assertTrue(report.contains("No files were deleted"))
            assertEquals(305, report.lineSequence().count { it.matches(Regex("\\d+\\. Indexed and complete")) })
            assertEquals(1, report.lineSequence().count { it.matches(Regex("\\d+\\. Complete, no verified index binding")) })
        } finally {
            base.deleteRecursively()
        }
    }
}
