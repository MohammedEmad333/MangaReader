package com.mangareader.app

import android.content.Context
import android.net.ConnectivityManager
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeUnit

/** Short, deferrable transfers; never starts or promotes a foreground service. */
class ScheduledAutoDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        val runner = DownloadItemRunner(context) {}
        when (runScheduledAutoTransfer(context, runner::download)) {
            AutoTransferResult.WAITING -> Result.retry()
            AutoTransferResult.IDLE -> Result.success()
            AutoTransferResult.DONE -> {
                ScheduledAutoDownloads.continueIfNeeded(context)
                Result.success()
            }
        }
    }
}

internal enum class AutoTransferResult { IDLE, WAITING, DONE }

internal suspend fun runScheduledAutoTransfer(
    context: Context,
    download: suspend (DownloadItem) -> String?,
    allowedNetwork: () -> Boolean = { scheduledDownloadNetworkAllowed(context) },
    storageAvailable: () -> Boolean = { context.filesDir.usableSpace >= 64L * 1024 * 1024 },
): AutoTransferResult {
    if (!DownloadQueue.pruneAutoDownloads(context)) return AutoTransferResult.WAITING
    if (DownloadQueue.autoHead() == null) return AutoTransferResult.IDLE
    if (!allowedNetwork() || !storageAvailable() || !DownloadQueue.transferLock.tryLock()) {
        return AutoTransferResult.WAITING
    }
    try {
        val item = DownloadQueue.autoHead() ?: return AutoTransferResult.IDLE
        if (DownloadQueue.manualTransferRequested || !DownloadQueue.stillEligibleAuto(context, item)) {
            return AutoTransferResult.WAITING
        }
        DownloadQueue.setActive(item.chapterId)
        DownloadQueue.setProgress(item.chapterId, ready = 0, total = null)
        try {
            return coroutineScope {
                val transfer = launch {
                    val failure = try {
                        withTimeout(120_000L) { download(item) }
                    } catch (timeout: TimeoutCancellationException) {
                        // Don't treat a scheduler timeout as a completed/failed transfer.
                        // Verified partial pages can resume in the next bounded run.
                        return@launch
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        sourceFailureMessage(error, error.javaClass.simpleName)
                    }
                    if (isActive && DownloadQueue.stillEligibleAuto(context, item)) {
                        DownloadQueue.finishAuto(context, item, failure)
                    }
                }
                // Wi-Fi-only is an actual transport check, not just UNMETERED.
                // This also interrupts a transfer whose row is paused or removed.
                val guard = launch {
                    while (isActive && transfer.isActive) {
                        if (!DownloadQueue.stillEligibleAuto(context, item) ||
                            !allowedNetwork() || !storageAvailable() || DownloadQueue.manualTransferRequested) {
                            transfer.cancel()
                            break
                        }
                        delay(350L)
                    }
                }
                transfer.join()
                guard.cancelAndJoin()
                if (item in DownloadQueue.items && DownloadQueue.stillEligibleAuto(context, item)) {
                    AutoTransferResult.WAITING
                } else {
                    AutoTransferResult.DONE
                }
            }
        } finally {
            DownloadQueue.setActive(null)
            if (item in DownloadQueue.items) DownloadQueue.setProgress(item.chapterId, 0, null)
        }
    } finally {
        DownloadQueue.transferLock.unlock()
    }
}

internal fun scheduledDownloadNetworkAllowed(context: Context): Boolean {
    if (!AutoDownloadPrefs.wifiOnly(context)) return true
    val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return false
    return !connectivity.isActiveNetworkMetered && AutoDownloadPrefs.networkAllowed(context)
}

internal object ScheduledAutoDownloads {
    private const val WORK_NAME = "scheduled_manga_download_transfer"

    fun kick(context: Context) {
        if (DownloadQueue.autoHead() != null) enqueue(context, ExistingWorkPolicy.KEEP)
    }

    fun continueIfNeeded(context: Context) {
        if (DownloadQueue.autoHead() != null) enqueue(context, ExistingWorkPolicy.APPEND_OR_REPLACE)
    }

    /** Called off the UI thread after opt-in or transport preferences change. */
    fun settingsChanged(context: Context, networkChanged: Boolean = false) {
        val app = context.applicationContext
        kotlin.concurrent.thread(name = "scheduled-download-settings", isDaemon = true) {
            runCatching {
                if (DownloadQueue.pruneAutoDownloads(app) && DownloadQueue.autoHead() != null) {
                    enqueue(app, if (networkChanged) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP)
                }
            }
        }
    }

    private fun enqueue(context: Context, policy: ExistingWorkPolicy) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (AutoDownloadPrefs.wifiOnly(context)) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true)
            .build()
        val request = OneTimeWorkRequestBuilder<ScheduledAutoDownloadWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30L, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(WORK_NAME, policy, request)
    }
}
