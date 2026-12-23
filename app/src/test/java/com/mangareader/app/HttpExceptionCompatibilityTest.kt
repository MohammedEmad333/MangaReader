package com.mangareader.app

import eu.kanade.tachiyomi.network.HttpException
import org.junit.Assert.assertEquals
import org.junit.Test

class HttpExceptionCompatibilityTest {
    /** Extension APKs link to this exact signature; a default argument is not enough. */
    @Test
    fun extensionsCanCallTheOneArgumentConstructor() {
        val constructor = HttpException::class.java.getConstructor(Int::class.javaPrimitiveType)
        val error = constructor.newInstance(429)
        assertEquals(429, error.code)
        assertEquals("HTTP error 429", error.message)
    }
}
