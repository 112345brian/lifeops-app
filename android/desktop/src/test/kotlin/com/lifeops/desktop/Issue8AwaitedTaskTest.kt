package com.lifeops.desktop

import com.lifeops.briefing.sync.SyncTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Issue8AwaitedTaskTest {
    private fun task(id: String, title: String) = SyncTask(id, title, 60_000, earliestStartEpochMillis = 0)

    private val old = task("local:1", "Laundry")

    @Test
    fun theNewTaskOfThatNameIsFound() {
        val awaited = AwaitedTask("  Laundry ", setOf("local:1"))
        assertNull(awaited.findIn(listOf(old)))
        assertEquals("local:3", awaited.findIn(listOf(old, task("local:2", "Synced in"), task("local:3", "Laundry")))?.id)
    }

    @Test
    fun aBlankTitleAnnouncesNothing() {
        assertNull(AwaitedTask("  ", emptySet()).findIn(listOf(old)))
    }
}
