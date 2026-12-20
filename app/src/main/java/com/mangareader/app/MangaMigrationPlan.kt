package com.mangareader.app

internal enum class MangaMigrationMode { Copy, Move }

internal enum class MigrationMarkState { Copy, AlreadyPresent, Unmatched }

internal enum class MigrationMatchProblem(val label: String) {
    MissingFromLiveOrigin("No longer in the original chapter list"),
    MissingNumber("Original source did not supply a chapter number"),
    AmbiguousOrigin("More than one original chapter has this number or ID"),
    MissingDestination("No destination chapter has this number"),
    AmbiguousDestination("More than one destination chapter has this number or ID"),
}

internal data class MigrationChapterMark(
    val origin: Chapter,
    val destination: Chapter?,
    val problem: MigrationMatchProblem?,
    val read: MigrationMarkState?,
    val bookmark: MigrationMarkState?,
)

internal data class MigrationMarkCounts(val toCopy: Int, val alreadyPresent: Int, val unmatched: Int)

internal fun List<MigrationChapterMark>.counts(
    mark: (MigrationChapterMark) -> MigrationMarkState?,
): MigrationMarkCounts {
    val states = mapNotNull(mark)
    return MigrationMarkCounts(
        states.count { it == MigrationMarkState.Copy },
        states.count { it == MigrationMarkState.AlreadyPresent },
        states.count { it == MigrationMarkState.Unmatched },
    )
}

internal data class MangaMigrationPlan(
    val originSourceName: String,
    val destinationSourceName: String,
    val origin: LibraryEntry,
    val destination: LibraryEntry,
    val destinationAlreadySaved: Boolean,
    val originIsLive: Boolean,
    val originCategories: Set<String>,
    val destinationCategories: Set<String>,
    val resultingCategoryNames: List<String>,
    val marks: List<MigrationChapterMark>,
) {
    val categories: Set<String> get() = destinationCategories + originCategories
    val canMove: Boolean get() = originIsLive && marks.none { it.problem != null }
}

// A display number may be inferred from a name. Migration never uses it as proof.
internal fun migrationChapterNumber(chapter: Chapter): Float? = chapter.reportedNumber
    .takeIf { it.isFinite() && it >= 0f }
    ?.let { if (it == 0f) 0f else it }

internal fun planMigrationChapterMarks(
    originChapters: List<Chapter>,
    targetChapters: List<Chapter>,
    cachedOnlyChapters: List<Chapter>,
    isOriginRead: (Chapter) -> Boolean,
    isOriginBookmarked: (Chapter) -> Boolean,
    isTargetRead: (Chapter) -> Boolean,
    isTargetBookmarked: (Chapter) -> Boolean,
): List<MigrationChapterMark> {
    val originByNumber = originChapters.groupBy(::migrationChapterNumber)
    val targetByNumber = targetChapters.groupBy(::migrationChapterNumber)
    val originIdCounts = originChapters.groupingBy(Chapter::id).eachCount()
    val targetIdCounts = targetChapters.groupingBy(Chapter::id).eachCount()
    val candidates = originChapters.distinctBy(Chapter::id) + cachedOnlyChapters
        .filterNot { it.id in originIdCounts }
        .distinctBy(Chapter::id)

    return candidates.mapNotNull { origin ->
        val read = isOriginRead(origin)
        val bookmark = isOriginBookmarked(origin)
        if (!read && !bookmark) return@mapNotNull null
        val number = migrationChapterNumber(origin)
        val possibleTargets = targetByNumber[number].orEmpty()
        val singleTarget = possibleTargets.singleOrNull()
        val problem = when {
            origin.id !in originIdCounts -> MigrationMatchProblem.MissingFromLiveOrigin
            origin.id.isBlank() || originIdCounts[origin.id] != 1 -> MigrationMatchProblem.AmbiguousOrigin
            number == null -> MigrationMatchProblem.MissingNumber
            originByNumber[number]?.size != 1 -> MigrationMatchProblem.AmbiguousOrigin
            possibleTargets.isEmpty() -> MigrationMatchProblem.MissingDestination
            singleTarget == null || singleTarget.id.isBlank() || targetIdCounts[singleTarget.id] != 1 ->
                MigrationMatchProblem.AmbiguousDestination
            else -> null
        }
        val destination = singleTarget.takeIf { problem == null }
        fun state(present: (Chapter) -> Boolean): MigrationMarkState = when {
            destination == null -> MigrationMarkState.Unmatched
            present(destination) -> MigrationMarkState.AlreadyPresent
            else -> MigrationMarkState.Copy
        }
        MigrationChapterMark(
            origin = origin,
            destination = destination,
            problem = problem,
            read = if (read) state(isTargetRead) else null,
            bookmark = if (bookmark) state(isTargetBookmarked) else null,
        )
    }.sortedBy { it.origin.id }
}
