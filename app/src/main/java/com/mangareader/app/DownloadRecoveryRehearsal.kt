package com.mangareader.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.File

internal const val REHEARSAL_SOURCE_ID = "rehearsal-source"
internal const val REHEARSAL_SERIES_ID = "rehearsal-series"
internal const val REHEARSAL_CHAPTER_ID = "rehearsal-chapter-1"
internal const val REHEARSAL_RELATIVE_PATH = "RehearsalSource/RehearsalSeries/Chapter 1"

internal fun rehearsalChapterFolder(context: Context): File =
    File(context.applicationContext.filesDir.canonicalFile, "downloads/$REHEARSAL_RELATIVE_PATH")

/** Seed once before the Activity or a worker can start an ordinary refresh. */
internal fun initializeDownloadRecoveryRehearsal(context: Context) {
    check(BuildConfig.REHEARSAL && context.packageName == "com.mangareader.app.rehearsal")
    val files = context.applicationContext.filesDir.canonicalFile
    val ready = File(files, ".download-rehearsal-seeded")
    if (ready.isFile) {
        check(DownloadPaths.pathFor(context, REHEARSAL_CHAPTER_ID) == REHEARSAL_RELATIVE_PATH)
        return
    }
    fun put(file: File, text: String) = DownloadIndexStorage.writeAtomic(file, text.encodeToByteArray())
    val folder = rehearsalChapterFolder(context)
    check(folder.isDirectory || folder.mkdirs())
    put(File(folder, ".chapterid"), REHEARSAL_CHAPTER_ID)
    put(File(folder, ".complete"), "1")
    val bitmap = Bitmap.createBitmap(256, 320, Bitmap.Config.ARGB_8888)
    try {
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(15, 27, 49))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.rgb(29, 210, 189)
        canvas.drawCircle(128f, 119f, 58f, paint)
        paint.color = Color.WHITE
        paint.textSize = 23f
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText("REHEARSAL", 128f, 226f, paint)
        paint.textSize = 17f
        canvas.drawText("PAGE 1", 128f, 257f, paint)
        File(folder, "0000.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    } finally {
        bitmap.recycle()
    }
    put(File(files, "downloads_index.json"), "[]")
    put(File(files, "download_paths.json"), """{"sources":{"rehearsal-source":"RehearsalSource"},"series":{"rehearsal-source|rehearsal-series":"RehearsalSeries"},"chapters":{"rehearsal-chapter-1":"$REHEARSAL_RELATIVE_PATH"}}""")
    check(DownloadPaths.pathFor(context, REHEARSAL_CHAPTER_ID) == REHEARSAL_RELATIVE_PATH)
    put(ready, "1")
}
