package com.mangareader.app

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

internal sealed interface MangaMigrationPreview {
    data class Ready(val plan: MangaMigrationPlan, val updated: Boolean = false) : MangaMigrationPreview
    data class Blocked(val reason: String, val retry: Boolean) : MangaMigrationPreview
}

internal sealed interface MangaMigrationResult {
    data object Applied : MangaMigrationResult
    data object WriteFailed : MangaMigrationResult
    data class ReviewAgain(val preview: MangaMigrationPreview) : MangaMigrationResult
}

internal data class MangaMigrationListings(
    val originName: String,
    val destinationName: String,
    val destination: LibraryEntry,
    val originLive: List<Chapter>,
    val originCached: List<Chapter>,
    val targetLive: List<Chapter>,
)

internal suspend fun loadMangaMigrationPreview(
    context: Context,
    from: MigrateFrom,
    targetSource: Source,
    targetSeries: Series,
): MangaMigrationPreview = withContext(Dispatchers.IO) {
    val listings = tryLoadMigrationListings(context, from, targetSource, targetSeries)
        ?: return@withContext unavailableMigrationPreview()
    migrationPreview(context, from, listings)
}

internal suspend fun applyMangaMigration(
    context: Context,
    from: MigrateFrom,
    targetSource: Source,
    targetSeries: Series,
    reviewed: MangaMigrationPlan,
    mode: MangaMigrationMode,
): MangaMigrationResult = withContext(Dispatchers.IO) {
    val listings = tryLoadMigrationListings(context, from, targetSource, targetSeries)
        ?: return@withContext MangaMigrationResult.ReviewAgain(unavailableMigrationPreview())
    commitMangaMigration(context, from, listings, reviewed, mode)
}

private fun unavailableMigrationPreview() = MangaMigrationPreview.Blocked(
    "Couldn't check the chapter lists. Nothing changed.", retry = true,
)

private suspend fun tryLoadMigrationListings(
    context: Context,
    from: MigrateFrom,
    targetSource: Source,
    targetSeries: Series,
): MangaMigrationListings? = try {
    loadMigrationListings(context, from, targetSource, targetSeries)
} catch (error: CancellationException) {
    throw error
} catch (error: Exception) {
    Log.w("MangaMigration", "Couldn't load the chapter lists", error)
    null
}

private suspend fun fetchMigrationChapters(load: suspend () -> List<Chapter>): List<Chapter> =
    withTimeoutOrNull(20_000L) {
        try {
            load().map { it.copy(handle = null) }.takeIf { it.any { chapter -> chapter.id.isNotBlank() } }.orEmpty()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            emptyList()
        }
    }.orEmpty()

private suspend fun loadMigrationListings(
    context: Context,
    from: MigrateFrom,
    source: Source,
    series: Series,
): MangaMigrationListings = coroutineScope {
    val originSource = SourceManager.list(context).firstOrNull { it.id == from.sourceId }
        ?.let { SourceManager.build(context, it) }
        ?: SourceManager.extensionSources(context).firstOrNull { it.id == from.sourceId }
    val origin = async {
        if (originSource == null || originSource.isAnime) emptyList()
        else fetchMigrationChapters {
            val restored = originSource.restoreSeries(from.seriesId, from.title)
                ?.takeIf { it.id == from.seriesId }
            if (restored == null) emptyList() else originSource.listChapters(restored)
        }
    }
    val target = async {
        if (source.isAnime || source.id == from.sourceId || from.isAnime) emptyList()
        else fetchMigrationChapters { source.listChapters(series) }
    }
    MangaMigrationListings(
        originName = originSource?.name ?: SourceNames.nameOf(context, from.sourceId),
        destinationName = source.name,
        destination = LibraryEntry(series.id, source.id, series.title, when (val cover = series.cover) {
            is String -> cover
            is File -> cover.absolutePath
            else -> ""
        }, addedAt = 0L),
        originLive = origin.await(),
        originCached = ChapterCache.load(context, from.sourceId, from.seriesId),
        targetLive = target.await(),
    )
}

internal fun migrationPreview(
    context: Context,
    from: MigrateFrom,
    listings: MangaMigrationListings,
): MangaMigrationPreview {
    return try {
        buildMigrationPreview(context, from, listings)
    } catch (error: Exception) {
        Log.w("MangaMigration", "Couldn't read saved state for migration", error)
        MangaMigrationPreview.Blocked("Couldn't read the saved library state. Nothing changed.", retry = true)
    }
}

private fun buildMigrationPreview(
    context: Context,
    from: MigrateFrom,
    listings: MangaMigrationListings,
): MangaMigrationPreview {
    val target = listings.destination
    if (from.isAnime || target.sourceId.isAnimeExtensionSourceId() || target.sourceId == from.sourceId) {
        return MangaMigrationPreview.Blocked("Choose a manga from a different source.", retry = false)
    }
    val library = Library.migrationEntries(context)
    val origin = library.firstOrNull { it.sourceId == from.sourceId && it.seriesId == from.seriesId }
        ?: return MangaMigrationPreview.Blocked("The original title is no longer in your library.", retry = false)
    if (hasLibrarySourceCollision(library, origin)) {
        return MangaMigrationPreview.Blocked("This original title ID also belongs to another saved source.", retry = false)
    }
    if (hasLibrarySourceCollision(library, target)) {
        return MangaMigrationPreview.Blocked("This destination ID already belongs to a different source in your library.", retry = false)
    }
    if (listings.targetLive.isEmpty()) {
        return MangaMigrationPreview.Blocked("Couldn't load chapters from ${listings.destinationName}. Nothing changed.", retry = true)
    }
    if (listings.originLive.isEmpty() && listings.originCached.isEmpty()) {
        return MangaMigrationPreview.Blocked("Couldn't load the original chapters and no saved list is available. Nothing changed.", retry = true)
    }

    val existing = library.firstOrNull { it.sourceId == target.sourceId && it.seriesId == target.seriesId }
    val originCategories = Categories.categoriesFor(context, origin.seriesId)
    val destinationCategories = Categories.categoriesFor(context, target.seriesId)
    val names = Categories.list(context).associate { it.id to it.name }
    val originIsLive = listings.originLive.isNotEmpty()
    return MangaMigrationPreview.Ready(MangaMigrationPlan(
        originSourceName = listings.originName,
        destinationSourceName = listings.destinationName,
        origin = origin,
        destination = existing ?: target,
        destinationAlreadySaved = existing != null,
        originIsLive = originIsLive,
        originCategories = originCategories,
        destinationCategories = destinationCategories,
        resultingCategoryNames = (destinationCategories + originCategories)
            .map { names[it] ?: "Unknown category" }.sorted(),
        marks = planMigrationChapterMarks(
            originChapters = if (originIsLive) listings.originLive else listings.originCached,
            targetChapters = listings.targetLive,
            cachedOnlyChapters = if (originIsLive) listings.originCached else emptyList(),
            isOriginRead = { ReadState.isRead(context, chapterKeyOf(origin.sourceId, it)) },
            isOriginBookmarked = { Bookmarks.isBookmarked(context, chapterKeyOf(origin.sourceId, it)) },
            isTargetRead = { ReadState.isRead(context, chapterKeyOf(target.sourceId, it)) },
            isTargetBookmarked = { Bookmarks.isBookmarked(context, chapterKeyOf(target.sourceId, it)) },
        ),
    ))
}

/** Reload both listings before reaching here. Re-read relevant preferences under the writer locks. */
internal fun commitMangaMigration(
    context: Context,
    from: MigrateFrom,
    listings: MangaMigrationListings,
    reviewed: MangaMigrationPlan,
    mode: MangaMigrationMode,
): MangaMigrationResult {
    val result = withLibraryProgressLocks {
        val current = migrationPreview(context, from, listings)
        when {
            current !is MangaMigrationPreview.Ready -> MangaMigrationResult.ReviewAgain(current)
            current.plan != reviewed || (mode == MangaMigrationMode.Move && !current.plan.canMove) ->
                MangaMigrationResult.ReviewAgain(current.copy(updated = true))
            persistMigration(context, current.plan, mode) -> MangaMigrationResult.Applied
            else -> MangaMigrationResult.WriteFailed
        }
    }
    if (result == MangaMigrationResult.Applied) {
        // This index is derived. Never call ChapterCache.save here: it can reconcile
        // downloaded file aliases, which is outside a library migration.
        runCatching {
            SeriesIndex.record(context, reviewed.destination.sourceId, reviewed.destination.seriesId, listings.targetLive)
            if (mode == MangaMigrationMode.Move) SeriesIndex.forget(context, setOf(reviewed.origin.seriesId))
        }.onFailure { Log.w("MangaMigration", "Couldn't refresh the library index", it) }
    }
    return result
}

// Library removal already calls Categories, so acquire those monitors in the
// same order. No network or derived index work while these are held.
internal inline fun <T> withLibraryProgressLocks(block: () -> T): T = synchronized(Library) {
    synchronized(Categories) {
        synchronized(ReadState) { synchronized(Bookmarks, block) }
    }
}

private fun persistMigration(context: Context, plan: MangaMigrationPlan, mode: MangaMigrationMode): Boolean {
    val prefs = context.getSharedPreferences("manga_reader", Context.MODE_PRIVATE)
    val editor = prefs.edit()
    val rollback = prefs.edit()
    try {
        val removeOrigin = mode == MangaMigrationMode.Move
        Library.stageMigration(context, editor, rollback, plan.origin, plan.destination, removeOrigin)
        Categories.stageMigration(context, editor, rollback, plan.origin.seriesId, plan.destination.seriesId,
            plan.categories, removeOrigin)
        for (mark in plan.marks) {
            val destination = mark.destination ?: continue
            val key = chapterKeyOf(plan.destination.sourceId, destination)
            if (mark.read == MigrationMarkState.Copy) ReadState.stageMigration(context, editor, rollback, key)
            if (mark.bookmark == MigrationMarkState.Copy) Bookmarks.stageMigration(context, editor, rollback, key)
        }
    } catch (error: Exception) {
        Log.w("MangaMigration", "Couldn't stage migration", error)
        return false
    }
    // SharedPreferences publishes in memory even when its disk write fails.
    // Restore the affected keys (and only those keys) on failure.
    if (runCatching { editor.commit() }.getOrDefault(false)) return true
    if (!runCatching { rollback.commit() }.getOrDefault(false)) {
        Log.e("MangaMigration", "Couldn't persist rollback")
    }
    return false
}

internal fun stageMigrationString(
    prefs: SharedPreferences,
    editor: SharedPreferences.Editor,
    rollback: SharedPreferences.Editor,
    key: String,
    value: String,
) {
    val before = prefs.getString(key, null)
    if (before == value) return
    if (before == null) rollback.remove(key) else rollback.putString(key, before)
    editor.putString(key, value)
}

internal fun stageMigrationMark(
    prefs: SharedPreferences,
    editor: SharedPreferences.Editor,
    rollback: SharedPreferences.Editor,
    key: String,
) {
    if (prefs.contains(key)) rollback.putBoolean(key, prefs.getBoolean(key, false)) else rollback.remove(key)
    editor.putBoolean(key, true)
}
