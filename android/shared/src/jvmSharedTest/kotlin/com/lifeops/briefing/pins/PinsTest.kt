package com.lifeops.briefing.pins

import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tags.TagAction
import com.lifeops.briefing.tags.tagEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinsTest {
    private fun task(id: String, vararg waits: String, done: Boolean = false) = SyncTask(
        id, id, 0L, earliestStartEpochMillis = 0L, completed = done, dependenciesJson = waits.joinToString(",", "[", "]") { "\"$it\"" })

    @Test fun `pinned tasks come in the order pinned and finished ones drop off`() {
        val tasks = listOf(task("a"), task("b"), task("c", done = true), task("d"))
        val stored = pinTask("b", true, 1) + pinTask("a", true, 2) + pinTask("c", true, 3) + pinTask("d", false, 4) +
            pinTask("gone", true, 5)
        assertEquals(listOf("b", "a"), pinnedTasks(stored, tasks).map { it.id })
    }

    @Test fun `tags show until hidden`() {
        assertTrue(tagShown(emptyMap(), "School"))
        assertFalse(tagShown(showTag("School", false), "School"))
        assertTrue(tagShown(showTag("School", true), "School"))
    }

    @Test fun `a hidden tag stays hidden when renamed`() {
        val stored = mapOf("listcolour:School" to "#1976D2") + showTag("School", false)
        val edit = tagEdit(TagAction.Change("School", newName = "Uni"), stored, emptyList())
        assertFalse(tagShown(stored + edit.settings, "Uni"))
        assertTrue(tagShown(stored + edit.settings, "School"))
    }

    @Test fun `a chain follows waits through loops and missing tasks`() {
        val tasks = listOf(task("a", "b", "gone"), task("b", "c"), task("c", "a"), task("other"))
        assertEquals(listOf("a", "b", "c"), chainOf("a", tasks).map { it.id })
        assertTrue(chainOf("gone", tasks).isEmpty())
    }
}
