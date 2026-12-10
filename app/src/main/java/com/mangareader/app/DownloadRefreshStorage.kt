package com.mangareader.app

import android.content.Context
import java.io.File

/** A shallow read-only observation, not proof of page integrity. */
internal data class DownloadRootAvailability(
    val path: String,
    val readable: Boolean,
    val writable: Boolean,
)

internal fun observeDownloadRootAvailability(context: Context): List<DownloadRootAvailability> {
    val app = context.applicationContext
    val selected = StorageLocation.chosen(app)
    val bases = listOfNotNull(selected, selected?.let(StorageLocation::appFolderIn), app.filesDir)
        .distinctBy { it.absolutePath }
    return bases.flatMap { base ->
        listOf(base, File(base, StorageLocation.DOWNLOADS), File(base, StorageLocation.CHAPTERS))
    }.distinctBy { it.absolutePath }.map { root ->
        DownloadRootAvailability(
            root.absolutePath,
            runCatching { root.isDirectory && root.canRead() }.getOrDefault(false),
            runCatching { root.isDirectory && root.canWrite() }.getOrDefault(false),
        )
    }
}
