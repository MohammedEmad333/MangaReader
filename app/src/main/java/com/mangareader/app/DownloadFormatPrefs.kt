package com.mangareader.app

import android.content.Context

internal object DownloadFormatPrefs {
    private const val SAVE_AS_CBZ = "save_new_manga_downloads_as_cbz"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("manga_reader", Context.MODE_PRIVATE)

    fun saveAsCbz(context: Context): Boolean = prefs(context).getBoolean(SAVE_AS_CBZ, false)

    fun setSaveAsCbz(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(SAVE_AS_CBZ, value).apply()
    }
}
