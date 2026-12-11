package com.mangareader.app

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/**
 * The readable folder each downloaded chapter lives in.
 *
 * `Downloads` names a chapter directory after an MD5 of its id, which is safe,
 * collision-free and completely opaque — the handoff's own words for it are
 * "that hash is one-way". That was fine while downloads were only ever reached
 * through the app. Once they live in a folder the user picked and can open in a
 * file manager, a directory called `9f2a1c…` is useless to them.
 *
 * So a chapter gets `<Source>/<Series>/<Chapter>` instead, and this is what
 * remembers which. It has to be a stored mapping rather than something computed
 * on demand, because the reverse — folder name back to chapter id — isn't
 * recoverable from a sanitised title, and `Downloads.dirFor` is handed nothing
 * but a chapter id.
 *
 * **Three things keep this from becoming a single point of failure.**
 *
 * 1. Every chapter directory carries a [ID_MARKER] file containing its own
 *    chapter id, so the tree describes itself. [rebuild] walks the folders and
 *    restores the whole mapping from those markers — losing this file costs a
 *    directory scan, not the library.
 * 2. It lives in `filesDir`, not in the user's folder, so a file manager can't
 *    delete it by accident and moving the storage location doesn't disturb it.
 * 3. `Downloads` falls back to the old hash layout whenever there's no entry
 *    here, so a chapter this doesn't know about is still found and still reads.
 *
 * Names are assigned once and then never recomputed. A source that renames
 * itself, or a series whose title is corrected by a details fetch, must not
 * strand a folder full of pages under the old name.
 */
internal data class RecoveredDownloadIdentity(
    val chapterId: String,
    val chapterName: String,
    val sourceId: String,
    val seriesId: String,
    val seriesTitle: String,
)

/** True only when a complete legacy folder has no usable chapter ID marker. */
internal fun hasUnmarkedCompleteDownloadFolders(root: File): Boolean {
    if (!root.isDirectory) return false
    return root.listFiles().orEmpty().any { source ->
        source.isDirectory && source.listFiles().orEmpty().any { series ->
            series.isDirectory && series.listFiles().orEmpty().any { chapter ->
                chapter.isDirectory && File(chapter, ".complete").isFile &&
                    File(chapter, ".chapterid").let { !it.isFile || it.length() == 0L }
            }
        }
    }
}

internal object DownloadPaths {

    private const val FILE = "download_paths.json"

    /** Written inside each chapter directory. Makes [rebuild] possible. */
    const val ID_MARKER = ".chapterid"

    /** Folder names longer than this get cut; the id suffix keeps them unique. */
    private const val MAX_NAME = 60

    // sourceId -> folder, "<sourceId>|<seriesId>" -> folder, chapterId -> full relative path
    private var sources = mutableMapOf<String, String>()
    private var series = mutableMapOf<String, String>()
    private var chapters = mutableMapOf<String, String>()
    private var loaded = false
    // Immutable last published map: the physical audit need not acquire the
    // path-recovery lock or load/rebuild metadata.
    @Volatile private var auditPaths: Map<String, String>? = null

    fun snapshotForAudit(): Map<String, String>? = auditPaths

    // ---------- lookup ----------

    /** `Source/Series/Chapter`, relative to the downloads root, or null. */
    @Synchronized
    fun pathFor(context: Context, chapterId: String): String? {
        load(context)
        return chapters[chapterId]
    }

    /** Every chapter this index has a folder for. */
    @Synchronized
    fun knownChapterIds(context: Context): Set<String> {
        load(context)
        return chapters.keys.toSet()
    }

    /**
     * Reconstructs source/series identity from the readable path index.
     *
     * This is specifically for installs that have complete chapter folders and
     * download_paths.json but predate downloads_index.json. The path index
     * already stores sourceId -> folder and sourceId|seriesId -> folder, so
     * throwing that identity away and relying only on Library/ChapterCache made
     * perfectly valid downloads disappear from the Downloads tab.
     */
    @Synchronized
    fun recoverIdentity(context: Context, chapterId: String): RecoveredDownloadIdentity? {
        load(context)
        val path = chapters[chapterId] ?: return null
        val parts = path.split('/')
        if (parts.size < 3) return null
        val sourceFolder = parts[0]
        val seriesFolder = parts[1]
        val chapterFolder = parts.drop(2).joinToString("/")

        // Corrupt/merged indices can have two owners for one folder.
        // Never guess one: a false match would assign another source's pages.
        val sourceId = uniqueDownloadFolderOwner(sources, sourceFolder)
            ?: return null
        val prefix = "$sourceId|"
        val seriesId = uniqueDownloadFolderOwner(series, seriesFolder, prefix)
            ?.removePrefix(prefix)
            ?.takeIf { it.isNotBlank() }
            ?: return null

        return RecoveredDownloadIdentity(
            chapterId = chapterId,
            chapterName = chapterFolder,
            sourceId = sourceId,
            seriesId = seriesId,
            seriesTitle = seriesFolder,
        )
    }

    @Synchronized
    fun forget(context: Context, chapterId: String) {
        forgetMany(context, listOf(chapterId))
    }

    /**
     * Drops many chapter paths and persists the mapping once.
     *
     * The series screen can delete hundreds of chapters at once; rewriting the
     * whole path index once per chapter makes that operation quadratic.
     */
    @Synchronized
    fun forgetMany(context: Context, chapterIds: Collection<String>) {
        if (chapterIds.isEmpty()) return
        load(context)
        var changed = false
        chapterIds.forEach { chapterId ->
            if (chapters.remove(chapterId) != null) changed = true
        }
        if (changed) save(context)
    }

    @Synchronized
    fun clear(context: Context) {
        sources = mutableMapOf()
        series = mutableMapOf()
        chapters = mutableMapOf()
        loaded = true
        save(context)
    }

    // ---------- assignment ----------

    /**
     * Picks the folder this chapter will live in, or returns the one it already
     * has. Called before the first page is fetched, because the download needs
     * somewhere to go.
     *
     * [sourceName] is the extension's display name, resolved by the service just
     * before this. When the extension has since been uninstalled there's nothing
     * to resolve and the source id is used, which is ugly and still correct.
     */
    @Synchronized
    fun register(context: Context, item: DownloadItem, sourceName: String?): String {
        load(context)
        chapters[item.chapterId]?.let { return it }

        val sourceFolder = sources.getOrPut(item.sourceId) {
            DownloadPathNaming.unique(
                desired = clean(sourceName.orEmpty(), fallback = item.sourceId),
                ownerId = item.sourceId,
                takenBy = sources.entries.associate { (id, folder) -> folder to id }
            )
        }

        val seriesKey = item.sourceId + "|" + item.seriesId.ifBlank { item.seriesTitle }
        val seriesFolder = series.getOrPut(seriesKey) {
            // Only siblings compete for a name: two sources may each have a
            // "Solo Leveling" and they don't collide, because they're in
            // different parents.
            val siblings = series.entries
                .filter { it.key.startsWith(item.sourceId + "|") }
                .associate { (key, folder) -> folder to key }
            DownloadPathNaming.unique(
                desired = clean(item.seriesTitle, fallback = "Unknown series"),
                ownerId = seriesKey,
                takenBy = siblings
            )
        }

        val parent = "$sourceFolder/$seriesFolder"
        val siblingChapters = chapters.entries
            .filter { it.value.startsWith("$parent/") }
            .associate { (id, path) -> path.substringAfterLast('/') to id }
        val chapterFolder = DownloadPathNaming.unique(
            desired = clean(item.chapterName, fallback = "Chapter"),
            ownerId = item.chapterId,
            takenBy = siblingChapters
        )

        val path = "$parent/$chapterFolder"
        chapters[item.chapterId] = path
        save(context)
        return path
    }

    /**
     * Rebuilds the chapter map by walking the tree and reading [ID_MARKER].
     *
     * Scan all known roots together so a fallback folder cannot hide the
     * selected tree (or vice versa). The markers recover chapter paths only;
     * source and series ownership still requires independent index metadata.
     */
    @Synchronized
    fun rebuild(context: Context, downloadsRoots: List<File>): Int {
        load(context)
        val before = chapters.toMap()
        val found = scan(downloadsRoots)
        if (chapters != before) save(context)
        return found
    }

    /** The walk itself, without the load/save around it, so [load] can reuse it. */
    private fun scan(downloadsRoots: List<File>): Int {
        val observed = collectScannedChapterMarkers(downloadsRoots)
        val unique = uniqueScannedChapterPaths(observed)
        // A duplicated marker in different folders is ambiguous, not a reason
        // to select whichever folder the filesystem listed last.
        val ambiguous = observed.mapTo(mutableSetOf()) { it.first } - unique.keys
        ambiguous.forEach(chapters::remove)
        chapters.putAll(unique)
        return unique.size
    }

    private data class RecoveryCandidate(
        val sourceId: String,
        val seriesId: String,
        val seriesTitle: String,
        val chapterId: String,
        val chapterName: String,
    )

    /**
     * Collect all local identity evidence before attempting to bind unmarked
     * directories. The index and library must agree; neither gets to claim a
     * same-named folder simply because its pass ran first.
     */
    @Synchronized
    fun recoverUnmarkedFromMetadata(
        context: Context,
        downloadsRoot: File,
        records: List<DownloadIndexRecord>,
        ensureCurrent: () -> Unit,
        reportProgress: (String, Int, Int) -> Unit = { _, _, _ -> },
    ): Int {
        load(context)
        if (!hasUnmarkedCompleteDownloadFolders(downloadsRoot)) return 0
        val candidates = buildList {
            records.forEach { record ->
                add(RecoveryCandidate(
                    record.sourceId, record.seriesId, record.title,
                    record.chapterId, record.chapterName,
                ))
            }
            val library = Library.list(context)
            reportProgress("Reading legacy library metadata", 0, library.size)
            library.forEachIndexed { index, entry ->
                ensureCurrent()
                ChapterCache.load(context, entry.sourceId, entry.seriesId).forEach { chapter ->
                    add(RecoveryCandidate(
                        entry.sourceId, entry.seriesId, entry.title, chapter.id, chapter.name,
                    ))
                }
                if (index == 0 || (index + 1) % 10 == 0 || index + 1 == library.size) {
                    reportProgress("Reading legacy library metadata", index + 1, library.size)
                }
            }
        }
        if (candidates.isEmpty()) return 0
        val sourceDirs = downloadsRoot.listFiles().orEmpty().filter { it.isDirectory }
        val sourceNames = SourceNames.all(context)
        val proposals = mutableListOf<LegacyRecoveryBinding>()
        val occupiedPaths = chapters.values.toSet()

        // Match the actual generated suffix for this owner, never another
        // owner's six-digit suffix. Do not overwrite pre-existing maps.
        val groups = candidates.filter {
            it.sourceId.isNotBlank() && it.seriesId.isNotBlank() && it.chapterId.isNotBlank()
        }.distinct().groupBy { it.sourceId to it.seriesId }.entries.toList()
        reportProgress("Matching legacy series folders", 0, groups.size)
        groups.forEachIndexed { index, (seriesKey, group) ->
            ensureCurrent()
            if (index % 10 == 0) reportProgress("Matching legacy series folders", index, groups.size)
            val owner = "${seriesKey.first}|${seriesKey.second}"
            val sourceNamesForOwner = buildSet {
                add(clean(seriesKey.first, seriesKey.first))
                sourceNames[seriesKey.first]?.takeIf { it.isNotBlank() }
                    ?.let { add(clean(it, seriesKey.first)) }
            }
            val sourceDir = uniqueMatchingDir(
                sourceDirs, sourceNamesForOwner, seriesKey.first, sources[seriesKey.first],
            ) ?: return@forEachIndexed
            if (sources.any { (id, folder) -> id != seriesKey.first && folder == sourceDir.name }) return@forEachIndexed
            val seriesDirs = sourceDir.listFiles().orEmpty().filter { it.isDirectory }
            group.groupBy { it.seriesTitle }.forEach seriesLoop@ { (title, chaptersForTitle) ->
                val seriesDir = uniqueMatchingDir(
                    seriesDirs, setOf(clean(title, "Unknown series")), owner, series[owner],
                ) ?: return@seriesLoop
                if (series.any { (key, folder) ->
                    key != owner && key.startsWith("${seriesKey.first}|") && folder == seriesDir.name
                }) return@seriesLoop
                val chapterDirs = seriesDir.listFiles().orEmpty().filter { it.isDirectory }
                chaptersForTitle.forEach chapterLoop@ { candidate ->
                    val chapterDir = uniqueMatchingDir(
                        chapterDirs, setOf(clean(candidate.chapterName, "Chapter")), candidate.chapterId, null,
                    ) ?: return@chapterLoop
                    val path = "${sourceDir.name}/${seriesDir.name}/${chapterDir.name}"
                    if (!isSafeStoredChapterPath(path)) return@chapterLoop
                    if (path in occupiedPaths || chapters.containsKey(candidate.chapterId)) return@chapterLoop
                    if (!File(chapterDir, ".complete").isFile) return@chapterLoop
                    // A present marker (even if blank or damaged) is evidence
                    // requiring separate review. Never overwrite it by name.
                    if (File(chapterDir, ID_MARKER).exists()) return@chapterLoop
                    proposals += LegacyRecoveryBinding(candidate.sourceId, candidate.seriesId, candidate.chapterId, path)
                }
            }
        }
        reportProgress("Matching legacy series folders", groups.size, groups.size)
        // A folder may match multiple records, and a record may match multiple
        // paths. Check the source, series and chapter relationships together.
        val valid = uniqueLegacyRecoveryBindings(proposals)
        var recovered = 0
        reportProgress("Checking legacy chapter bindings", 0, valid.size)
        for ((index, binding) in valid.withIndex()) {
            ensureCurrent()
            if (index % 10 == 0) reportProgress("Checking legacy chapter bindings", index, valid.size)
            val directory = File(downloadsRoot, binding.path)
            val marker = File(directory, ID_MARKER)
            if (!inspectOfflineChapter(directory).isComplete) continue
            ensureCurrent()
            val written = runCatching {
                // Reserve a new marker without replacing any existing file.
                if (!marker.createNewFile()) false
                else {
                    marker.writeText(binding.chapterId)
                    true
                }
            }.getOrDefault(false)
            if (!written) continue
            val parts = binding.path.split('/')
            chapters[binding.chapterId] = binding.path
            sources[binding.sourceId] = parts[0]
            series["${binding.sourceId}|${binding.seriesId}"] = parts[1]
            recovered++
        }
        if (recovered > 0) save(context)
        reportProgress("Checking legacy chapter bindings", valid.size, valid.size)
        return recovered
    }

    private fun uniqueMatchingDir(
        dirs: List<File>,
        desiredNames: Set<String>,
        ownerId: String,
        assignedName: String?,
    ): File? {
        val matches = dirs.filter { dir ->
            if (assignedName != null) dir.name == assignedName
            else desiredNames.any { desired ->
                legacyDownloadFolderMatches(dir.name, desired, ownerId)
            }
        }
        return matches.singleOrNull()
    }
    // ---------- naming ----------

    /**
     * Public test/call surface retained; naming policy lives in
     * [DownloadPathNaming].
     */
    fun clean(raw: String, fallback: String): String =
        DownloadPathNaming.clean(raw, fallback)

    // ---------- persistence ----------

    private fun file(context: Context) =
        File(context.applicationContext.filesDir, FILE)

    private fun load(context: Context) {
        if (loaded) return
        loaded = true
        val f = file(context)
        val atomic = AtomicFile(f)
        if (f.exists() || File(f.path + ".bak").exists()) {
            val parsed = runCatching {
                val root = JSONObject(
                    atomic.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
                )
                Triple(
                    readMap(root.optJSONObject("sources"), false),
                    readMap(root.optJSONObject("series"), false),
                    readMap(root.optJSONObject("chapters"), true),
                )
            }.getOrNull()
            if (parsed != null) {
                sources = parsed.first
                series = parsed.second
                chapters = parsed.third
                auditPaths = chapters.toMap()
                return
            }
            // A corrupt index is not proof that downloads disappeared. Rebuild
            // chapter paths from the markers, rather than leaving a blank cache.
        }
        // No index file: either a fresh install, or someone cleared app storage
        // while the downloads sat safely in a folder outside it. The second case
        // is the one worth handling, and the markers make it recoverable — so
        // scan once per process rather than quietly reporting nothing downloaded.
        scan(StorageLocation.downloadReadRoots(context))
        if (chapters.isNotEmpty()) save(context)
        else auditPaths = emptyMap()
    }

    private fun readMap(
        obj: JSONObject?,
        chapterPaths: Boolean,
    ): MutableMap<String, String> {
        val out = mutableMapOf<String, String>()
        if (obj == null) return out
        for (key in obj.keys()) {
            val value = obj.optString(key)
            val valid = if (chapterPaths) isSafeStoredChapterPath(value)
                else isSafeStoredDownloadFolder(value)
            if (key.isNotBlank() && valid) out[key] = value
        }
        return out
    }

    private fun save(context: Context) {
        auditPaths = chapters.toMap()
        runCatching {
            val root = JSONObject()
                .put("sources", writeMap(sources))
                .put("series", writeMap(series))
                .put("chapters", writeMap(chapters))
            val atomic = AtomicFile(file(context))
            val output = atomic.startWrite()
            try {
                output.write(root.toString().toByteArray(Charsets.UTF_8))
                atomic.finishWrite(output)
            } catch (error: Exception) {
                atomic.failWrite(output)
                throw error
            }
        }
    }

    private fun writeMap(map: Map<String, String>): JSONObject {
        val obj = JSONObject()
        map.forEach { (key, value) -> obj.put(key, value) }
        return obj
    }
}
