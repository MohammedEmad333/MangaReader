package com.mangareader.app

import java.text.Normalizer
import java.util.Locale

/** Stable IDs describe only built-in, always reachable settings, never device values. */
internal enum class SettingsSearchTarget(
    val section: SettingsSection,
    val label: String,
    vararg terms: String,
) {
    THEME(SettingsSection.APPEARANCE, "Theme", "dark mode", "light mode", "system theme", "color scheme"),
    AMOLED(SettingsSection.APPEARANCE, "Pure black dark mode", "amoled", "oled", "black background"),
    COVER_SIZE(SettingsSection.LIBRARY, "Cover size", "cover tiles", "browse size"),
    CATEGORIES(SettingsSection.LIBRARY, "Edit categories", "organize library", "groups"),
    CHECK_FREQUENCY(SettingsSection.LIBRARY, "Check frequency", "chapter schedule", "automatic chapter checks", "when to check for updates"),
    CHECK_WIFI(SettingsSection.LIBRARY, "Wi-Fi only for scheduled checks", "wifi only for scheduled checks", "update checks network"),
    SKIP_COMPLETE(SettingsSection.LIBRARY, "Skip completed series", "fully read", "refresh policy"),
    REFRESH_AGAIN(SettingsSection.LIBRARY, "Refresh again", "minimum age", "refresh interval", "refresh policy"),
    UPDATE_NOTIFICATIONS(SettingsSection.LIBRARY, "Notify when new chapters are detected", "chapter notifications", "update alerts"),
    DETECTED_UPDATES(SettingsSection.LIBRARY, "Detected chapter updates", "chapter updates history", "new releases"),
    READING_MODE(SettingsSection.READER, "Reading mode", "vertical scroll", "webtoon", "page layout"),
    ROTATION(SettingsSection.READER, "Rotation", "orientation", "portrait", "landscape"),
    SIDE_PADDING(SettingsSection.READER, "Side padding", "margins", "page width"),
    READER_BACKGROUND(SettingsSection.READER, "Background", "page background", "reader color"),
    PAGE_NUMBERS(SettingsSection.READER, "Show page number", "page counter", "page numbers"),
    FULLSCREEN(SettingsSection.READER, "Fullscreen", "full screen", "system bars", "immersive"),
    KEEP_AWAKE(SettingsSection.READER, "Keep screen on", "screen timeout", "prevent sleep", "keep awake"),
    GRAYSCALE(SettingsSection.READER, "Grayscale", "greyscale", "black and white"),
    INVERT_COLORS(SettingsSection.READER, "Invert colours", "invert colors", "negative"),
    BRIGHTNESS(SettingsSection.READER, "Custom brightness", "brightness", "screen dim", "system brightness"),
    DOWNLOAD_QUEUE(SettingsSection.DOWNLOADS, "Download queue", "pending downloads", "failed downloads"),
    BACKGROUND_DOWNLOADS(SettingsSection.DOWNLOADS, "Download after scheduled checks", "auto download", "background downloads", "automatic downloads"),
    DOWNLOAD_WIFI(SettingsSection.DOWNLOADS, "Wi-Fi only", "wifi only", "unmetered", "mobile data"),
    DOWNLOAD_CAP(SettingsSection.DOWNLOADS, "New chapters per series", "auto download limit", "newest chapters"),
    CBZ(SettingsSection.DOWNLOADS, "Save new manga downloads as CBZ", "cbz", "archive format", "comic book zip"),
    SAVED_DOWNLOADS(SettingsSection.DOWNLOADS, "Downloaded chapters", "offline storage", "saved files"),
    REPOSITORIES(SettingsSection.BROWSE, "Extension repositories", "extension repos", "add repo", "extension catalog"),
    ADULT_SOURCES(SettingsSection.BROWSE, "Show 18+ sources", "adult content", "nsfw"),
    UNCLASSIFIED_SOURCES(SettingsSection.BROWSE, "Unclassified sources", "unknown age rating"),
    PINNED_SEARCH(SettingsSection.BROWSE, "Pinned sources only", "global manga search", "pinned sources"),
    STORAGE_LOCATION(SettingsSection.DATA, "Storage location", "change folder", "sd card", "download location"),
    IMPORT_BACKUP(SettingsSection.DATA, "Import Tachiyomi backup", "tachibk", "Mihon backup"),
    BACKUP_RESTORE(SettingsSection.DATA, "Backup and restore", "create backup", "restore backup", "manual backup"),
    BACKUP_FREQUENCY(SettingsSection.DATA, "Automatic backup frequency", "backup schedule", "automatic backups"),
    CHECK_BACKUPS(SettingsSection.DATA, "Check saved backup files", "verify archive", "backup audit"),
    INCOGNITO(SettingsSection.PRIVACY, "Incognito mode", "private reading", "reading history"),
    SECURE_SCREEN(SettingsSection.PRIVACY, "Secure screen", "screenshot", "recent apps", "screen capture"),
    COOKIES(SettingsSection.ADVANCED, "Clear cookies", "sign out of sources", "clear cloudflare"),
    APP_VERSION(SettingsSection.ADVANCED, "Yomu", "app version", "about", "build number");

    val searchTerms: List<String> = terms.toList()
}

private val nonWord = Regex("[^\\p{L}\\p{N}]+")
private val diacritics = Regex("\\p{M}+")
internal fun normalizeSettingsQuery(value: String): String =
    nonWord.replace(diacritics.replace(Normalizer.normalize(value, Normalizer.Form.NFD), "")
        .lowercase(Locale.ROOT), " ").trim()

private data class SearchableSetting(
    val target: SettingsSearchTarget,
    val title: String,
    val terms: List<String>,
    val titleWords: List<String> = title.split(' '),
    val words: List<String> = (listOf(title) + terms + normalizeSettingsQuery(target.section.title))
        .flatMap { it.split(' ') }.distinct(),
)

private val settingsSearchIndex by lazy {
    SettingsSearchTarget.entries.map { setting ->
        SearchableSetting(setting, normalizeSettingsQuery(setting.label), setting.searchTerms.map(::normalizeSettingsQuery))
    }
}

internal fun searchSettings(query: String): List<SettingsSearchTarget> {
    val normalized = normalizeSettingsQuery(query)
    if (normalized.isEmpty()) return emptyList()
    val tokens = normalized.split(' ').distinct()
    return settingsSearchIndex.mapNotNull { setting ->
        val rank = when {
            normalized == setting.title -> 0
            setting.title.startsWith(normalized) -> 1
            normalized in setting.terms -> 2
            tokens.all { token -> setting.titleWords.any { it.startsWith(token) } } -> 3
            tokens.all { token -> setting.words.any { it.startsWith(token) } } -> 4
            else -> return@mapNotNull null
        }
        rank to setting.target
    }.sortedWith(compareBy({ it.first }, { it.second.ordinal })).map { it.second }
}
