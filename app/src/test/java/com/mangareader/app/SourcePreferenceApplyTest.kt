package com.mangareader.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SourcePreferenceApplyTest {
    private class Store(var value: Any? = null) {
        var writes = 0
        fun persist(v: Any) { value = v; writes++ }
    }

    private fun apply(store: Store, newValue: Any, listener: () -> Boolean) =
        applyPreferenceChange("key", newValue, listener, { store.value }, store::persist)

    @Test fun acceptedValueIsSaved() {
        val store = Store("old")
        assertEquals(SourcePrefApplyResult.Saved, apply(store, "new") { true })
        assertEquals("new", store.value)
        assertEquals(1, store.writes)
    }

    @Test fun rejectedValueIsNotSaved() {
        val store = Store("old")
        assertEquals(SourcePrefApplyResult.Rejected, apply(store, "bad") { false })
        assertEquals("old", store.value)
        assertEquals(0, store.writes)
    }

    @Test fun throwingListenerDoesNotSaveOrCrash() {
        val store = Store(true)
        val result = apply(store, false) { error("extension bug") }
        assertTrue(result is SourcePrefApplyResult.Failed)
        assertEquals(true, store.value)
        assertEquals(0, store.writes)
    }

    @Test fun linkageErrorFromExtensionIsContained() {
        val store = Store("old")
        val result = apply(store, "new") { throw NoClassDefFoundError("okhttp3/Missing") }
        assertTrue(result is SourcePrefApplyResult.Failed)
        assertEquals(0, store.writes)
    }

    @Test(expected = OutOfMemoryError::class)
    fun fatalVmErrorsAreNotSwallowed() {
        apply(Store(), "x") { throw OutOfMemoryError() }
    }

    @Test fun listenerThatPersistsItselfDoesNotCauseSecondWrite() {
        val store = Store("old")
        val result = apply(store, "new") { store.value = "new"; true }
        assertEquals(SourcePrefApplyResult.Saved, result)
        assertEquals(0, store.writes)
    }

    @Test fun setsAreStoredAsStringSets() {
        val store = Store()
        apply(store, setOf("a", "b", 3)) { true }
        assertEquals(setOf("a", "b"), store.value)
    }

    @Test fun unsupportedTypesAreNotPassedToListener() {
        var called = false
        val result = apply(Store(), 42) { called = true; true }
        assertEquals(SourcePrefApplyResult.Unsupported, result)
        assertTrue(!called)
    }

    @Test fun listenerSeesTheNewValueBeforePersistence() {
        val store = Store("old")
        var seenBeforeWrite: Any? = null
        apply(store, "new") { seenBeforeWrite = store.value; true }
        assertEquals("old", seenBeforeWrite)
    }
}
