package com.lifeops.briefing.views

import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.FakePartRules
import com.lifeops.briefing.ui.TaskView
import com.lifeops.briefing.ui.viewFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class AppViewsTest {
    private fun task(id: String) = SyncTask(id, id, 3_600_000, earliestStartEpochMillis = 0)

    @Test
    fun `each task list holds the tasks its filter gives`() {
        val tasks = listOf(
            task("loose"), task("tagged").copy(tags = listOf("x")),
            task("done").copy(completed = true), task("both").copy(tags = listOf("x", "y"), completed = true),
        )
        val views = PartTaskViews(FakePartRules())
        for (list in listOf(TaskView.Inbox, TaskView.All, TaskView.Completed, TaskView.Named("x"))) {
            val shared = views.apply(
                SavedView("v", "v", list.viewFilter), tasks, Instant.EPOCH, ZoneId.of("UTC"),
            ).flatMap { group -> group.tasks.map { it.id } }
            assertEquals(list.title, tasks.filter(list::holds).map { it.id }.sorted(), shared.sorted())
        }
    }

    @Test
    fun `the untagged condition is saved and read back`() {
        val view = SavedView("1", "Loose", TaskFilter(untagged = true))
        assertEquals(view, savedViewOf("1", savedViewJson(view)))
    }

    @Test
    fun `built-in views come first and a saved one cannot take their place`() {
        val mine = SavedView("1", "Mine")
        val offered = offeredViews(listOf(SavedView(BuiltInViews.BOARD.id, "Other"), mine))
        assertEquals(listOf(BuiltInViews.PROJECTS, BuiltInViews.MILESTONES, BuiltInViews.BOARD, mine), offered)
    }

    @Test
    fun `a view is found by id or by name in any case`() {
        val saved = savedViews(mapOf("view:1" to savedViewJson(SavedView("1", "Mine")), "view:2" to "", "default" to "x"))
        assertEquals("1", offeredView("1", saved)?.id)
        assertEquals("1", offeredView("mine", saved)?.id)
        assertEquals(BuiltInViews.PROJECTS, offeredView("projects", saved))
        assertEquals(BuiltInViews.PROJECTS, offeredView("has steps", saved))
        assertEquals("builtin:projects", BuiltInViews.PROJECTS.id)
        assertNull(offeredView("", saved))
    }
}
