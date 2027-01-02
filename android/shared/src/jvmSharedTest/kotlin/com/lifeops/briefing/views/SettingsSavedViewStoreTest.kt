package com.lifeops.briefing.views

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsSavedViewStoreTest {
    private val settings = mutableMapOf("default" to "x")
    private var writes = 0
    private val store = SettingsSavedViewStore({ settings.toMap() }) { key, value -> writes++; settings[key] = value }

    private val full = SavedView(
        "1", "B \"quoted\"",
        TaskFilter(
            tags = setOf("b", "a"), statuses = setOf(Status.DONE, Status.BLOCKED), priorities = setOf(2, -1),
            hasParts = true, hasDue = false, waits = true, noOwnWork = false, repeats = true,
            partOf = "w", text = "some words",
        ),
        GroupBy.WHOLE, SortBy.COMPLETED, descending = true,
    )

    @Test
    fun `a saved view reads back as it was, and views are listed by name`() {
        val plain = SavedView("2", "A")
        store.save(full)
        store.save(plain)
        assertEquals(listOf(plain, full), store.all())
        store.save(plain.copy(name = "C"))
        assertEquals(listOf(full, plain.copy(name = "C")), store.all())
    }

    @Test
    fun `a deleted view stays as an empty value, and an unknown id writes nothing`() {
        store.save(full)
        store.delete("1")
        assertEquals("", settings["view:1"])
        assertEquals(emptyList<SavedView>(), store.all())
        store.delete("1")
        store.delete("nothing")
        assertEquals(2, writes)
    }

    @Test
    fun `what cannot be read is not listed`() {
        for (json in listOf(
            "", "{", "[]", "{}", "{\"name\":\"n\",\"group\":\"LATER\",\"sort\":\"HAND\"}",
            "{\"name\":\"n\",\"group\":\"NONE\",\"sort\":\"HAND\",\"tags\":[1]}",
            "{\"name\":\"n\",\"group\":\"NONE\",\"sort\":\"HAND\",\"statuses\":[\"LATER\"]}",
        )) assertNull(json, savedViewOf("1", json))
    }
}
