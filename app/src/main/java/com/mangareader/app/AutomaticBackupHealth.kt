package com.mangareader.app

/**
 * Coarse, user-facing reason for a failed automatic backup. Only the [key] is
 * persisted — never a path, exception message or payload — so the status
 * shown in Settings cannot leak storage locations or source data.
 * (Ported from the unmerged feat/backup-recovery-ux-v0322 branch.)
 */
internal enum class AutomaticBackupFailure(val key: String, val help: String) {
    STORAGE("storage", "The backup folder is unavailable. Check the storage location and its permission."),
    ENCRYPTION("encryption", "The device's encryption key could not be used. Create a password-protected manual backup instead."),
    DATA("data", "Yomu could not read its own settings to back them up."),
    WRITE("write", "The new backup could not be written and verified (storage may be full)."),
    ;

    companion object {
        fun from(key: String?): AutomaticBackupFailure? = entries.firstOrNull { it.key == key }
    }
}

/** Pure projection of recorded automatic backup attempts, never an uptime check. */
internal data class AutomaticBackupHealth(
    val status: String,
    val retryRecommended: Boolean,
)

internal fun automaticBackupHealth(
    lastSuccessAt: Long,
    lastAttemptAt: Long,
    lastAttemptSucceeded: Boolean,
    failure: AutomaticBackupFailure? = null,
): AutomaticBackupHealth = when {
    lastAttemptAt > 0L && !lastAttemptSucceeded ->
        AutomaticBackupHealth(
            status = buildString {
                append(
                    if (lastSuccessAt > 0L) "Last attempt failed. The last successful backup was kept. "
                    else "The last attempt failed and no successful backup has been recorded. ",
                )
                append(failure?.help ?: "Check your storage location.")
                append(" Then try again.")
            },
            retryRecommended = true,
        )
    lastSuccessAt > 0L ->
        AutomaticBackupHealth("Last automatic backup succeeded.", retryRecommended = false)
    else ->
        AutomaticBackupHealth("No successful automatic backup recorded.", retryRecommended = false)
}
