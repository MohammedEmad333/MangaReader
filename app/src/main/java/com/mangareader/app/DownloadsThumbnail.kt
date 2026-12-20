package com.mangareader.app

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import coil.compose.AsyncImage
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun DownloadsThumbnail(entry: DownloadedSeries, allowPage: Boolean, modifier: Modifier) {
    val context = LocalContext.current.applicationContext
    val covers by produceState<List<Any>?>(null, context, entry.sourceId, entry.seriesId, entry.cover) {
        value = withContext(Dispatchers.IO) {
            listOfNotNull(DownloadCovers.cached(context, entry.sourceId, entry.seriesId), coverModel(entry.cover))
                .distinct()
        }
    }
    var failedCovers by remember(covers, entry.sourceId, entry.seriesId) { mutableStateOf(0) }
    val chapterId = entry.chapters.firstOrNull()?.chapterId?.takeIf {
        allowPage && covers?.let { models -> failedCovers >= models.size } == true
    }
    val page by produceState<Pair<String, File?>?>(null, context, chapterId) {
        value = chapterId?.let { id ->
            id to withContext(Dispatchers.IO) {
                runCatching { localDownloadsThumbnailPage(context, id) }.getOrNull()
            }
        }
    }
    val cover = covers?.getOrNull(failedCovers)
    val model = cover ?: page?.takeIf { it.first == chapterId }?.second
    var loaded by remember(model) { mutableStateOf(false) }
    Surface(modifier = modifier, color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = MaterialTheme.shapes.small) {
        Box(contentAlignment = Alignment.Center) {
            if (!loaded) {
                Icon(
                    if (entry.sourceId.isAnimeExtensionSourceId()) Icons.Default.PlayArrow else Icons.AutoMirrored.Filled.MenuBook,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (model != null) {
                AsyncImage(
                    model = model,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().then(if (loaded) Modifier.testTag("downloads-thumbnail") else Modifier),
                    onSuccess = { loaded = true },
                    onError = {
                        loaded = false
                        if (cover != null) failedCovers++
                    },
                )
            }
        }
    }
}

// Use only the already-resolved base and published path map. Loading the normal
// reader path could trigger a storage write probe or a path-index rebuild.
private fun localDownloadsThumbnailPage(context: Context, chapterId: String): File? {
    val active = StorageLocation.peekResolvedBase(context) ?: return null
    val selected = StorageLocation.chosen(context)
    val selectedBase = selected?.let(StorageLocation::appFolderIn)
    val storedId = DownloadAliases.resolve(context, chapterId)
    val roots = listOfNotNull(active, selectedBase, context.filesDir)
    val directory = resolveDownloadDirectory(
        activeRoot = File(active, StorageLocation.DOWNLOADS),
        modernRoots = roots.map { File(it, StorageLocation.DOWNLOADS) },
        legacyRoots = (listOfNotNull(active, selected, context.filesDir, selectedBase))
            .map { File(it, StorageLocation.CHAPTERS) },
        storedId = storedId,
        chapterId = chapterId,
        assigned = DownloadPaths.snapshotForAudit()?.get(storedId),
    )
    val completion = readDownloadCompletionMarker(directory) ?: return null
    val marker = File(directory, DownloadPaths.ID_MARKER)
    if (marker.exists() && marker.readText().trim() !in setOf(storedId, chapterId)) return null
    if (isCbzCompletionMarker(completion)) {
        if (!marker.isFile) return null
        return openCachedCbzPages(context, chapterId, directory, completion, firstPageOnly = true).singleOrNull()
    }
    return directory.listFiles()?.singleOrNull {
        it.name.substringBefore('.').toIntOrNull() == 0 && isStoredChapterPage(it)
    }
}
