package com.lifeops.desktop

import com.lifeops.briefing.tasks.partIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PartOfStoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `a task added as a part is linked to its whole in the same change`() {
        val store = TaskStore(folder.root)
        val whole = store.add("Move", 30)
        val part = store.add("Pack", 30, extras = TaskExtras(partOf = whole.id))
        assertEquals(listOf(part.id), store.list().tasks.single { it.id == whole.id }.partIds)
        // The part is a share of the whole's work, as one added from its card is.
        assertTrue(store.list().tasks.single { it.id == whole.id }.noOwnWork)
        // A whole that is gone is left out, and the task is still made.
        store.add("Clean", 30, extras = TaskExtras(partOf = "local:gone"))
        assertEquals(3, store.list().tasks.size)
    }
}
