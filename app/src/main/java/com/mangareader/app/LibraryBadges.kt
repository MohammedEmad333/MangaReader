package com.mangareader.app

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal data class LibraryBadges(val storage: DownloadStorageKey, val ids: Set<String>)

internal suspend fun refreshLibraryBadges(
    enabled: Boolean,
    current: () -> BadgeKey,
    verify: suspend (BadgeKey) -> Set<String>,
    previous: LibraryBadges?,
    publish: (LibraryBadges?) -> Unit,
) {
    if (!enabled) {
        publish(null)
        return
    }
    fun identityOrNull(): BadgeKey? = try {
        current()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    repeat(3) { attempt ->
        val expected = identityOrNull()
        if (previous?.storage != expected?.storage) publish(null)
        if (expected != null) {
            val ids = try {
                verify(expected)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null // A failed read is not evidence of an empty index.
            }
            val latest = identityOrNull()
            if (latest?.storage != expected.storage) publish(null)
            if (ids != null && latest == expected) {
                publish(LibraryBadges(expected.storage, ids))
                return
            }
        }
        if (attempt < 2) delay(250L shl attempt)
    }
}

@Composable
internal fun rememberLibraryBadges(context: Context, enabled: Boolean): Set<String> {
    if (!enabled) return emptySet()
    val app = context.applicationContext
    val revision by DownloadIndex.changes.collectAsState()
    val activity = context as? ComponentActivity
    var paused by remember { mutableStateOf(false) }
    var resume by remember { mutableIntStateOf(0) }
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) paused = true
            if (event == Lifecycle.Event.ON_RESUME && paused) {
                resume++
                paused = false
            }
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose { activity?.lifecycle?.removeObserver(observer) }
    }

    // Only preferences and permission identity here. Directory scans stay on IO.
    fun identity() = DownloadIndex.badgeKey(app)
    val storage = remember(revision, resume) {
        try {
            identity().storage
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            null
        }
    }
    var snapshot by remember(storage) { mutableStateOf<LibraryBadges?>(null) }
    LaunchedEffect(revision, resume, paused) {
        if (paused) return@LaunchedEffect
        refreshLibraryBadges(enabled, ::identity, { key ->
            withContext(Dispatchers.IO) {
                StartupTimings.backgroundOnce("Downloaded ids") {
                    DownloadIndex.verifiedIds(app, key)
                }
            }
        }, snapshot) { snapshot = it }
    }
    return snapshot?.ids.orEmpty()
}
