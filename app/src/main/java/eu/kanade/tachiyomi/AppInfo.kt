package eu.kanade.tachiyomi

import android.os.Build
import androidx.annotation.Keep
import com.mangareader.app.BuildConfig

/** Host details that extensions look up by this exact name (extensions-lib 1.3). */
@Keep
@Suppress("unused")
object AppInfo {
    fun getVersionCode(): Int = BuildConfig.VERSION_CODE

    fun getVersionName(): String = BuildConfig.VERSION_NAME

    /** Image types the reader can show. AVIF decoding arrived in Android 12. */
    fun getSupportedImageMimeTypes(): List<String> = buildList {
        addAll(listOf("image/jpeg", "image/png", "image/webp", "image/gif"))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) add("image/heif")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add("image/avif")
    }
}
