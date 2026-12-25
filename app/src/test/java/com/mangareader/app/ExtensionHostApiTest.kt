package com.mangareader.app

import eu.kanade.tachiyomi.AppInfo
import kotlin.coroutines.Continuation
import okhttp3.CacheControl
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertNotNull
import org.junit.Test

/** Extensions link by JVM signature, which a source-compatible edit can still break. */
class ExtensionHostApiTest {
    @Test fun requestHelpersKeepTheSignaturesExtensionsCall() {
        val requests = Class.forName("eu.kanade.tachiyomi.network.RequestsKt")
        for (url in listOf(String::class.java, HttpUrl::class.java)) {
            assertNotNull(
                requests.getMethod(
                    "get\$default", OkHttpClient::class.java, url, Headers::class.java,
                    CacheControl::class.java, Continuation::class.java,
                    Int::class.javaPrimitiveType, Any::class.java,
                ),
            )
        }
    }

    @Test fun hostDetailsAndScriptEngineAreProvided() {
        assertNotNull(AppInfo::class.java.getMethod("getVersionCode"))
        assertNotNull(AppInfo::class.java.getMethod("getVersionName"))
        assertNotNull(AppInfo::class.java.getMethod("getSupportedImageMimeTypes"))
        assertNotNull(Class.forName("app.cash.quickjs.QuickJs", false, javaClass.classLoader))
    }
}
