package com.lifeops.briefing.lists

import com.lifeops.briefing.scheduling.ANY_TIME
import com.lifeops.briefing.sync.SyncTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class TaskListsTest {
    private fun task(id: String, list: String?, done: Boolean = false) =
        SyncTask(id = id, title = id, estimatedDurationMillis = 60_000, earliestStartEpochMillis = 0,
            listName = list, completed = done)

    private val tasks = listOf(task("1", "Home"), task("2", "Home", done = true), task("3", "Work"), task("4", null))
    private val stored = mapOf(
        "listcolour:Home" to "#1976D2", "listcolour:Empty" to "#D32F2F", "list:Home" to "w",
    )

    private fun apply(edit: ListEdit, on: List<SyncTask> = tasks) = on.filter { it.id !in edit.delete }
        .map { edit.tasks[it.id]?.invoke(it) ?: it }

    @Test
    fun `stored and merely named lists are all lists, each its own colour`() {
        val lists = taskLists(stored, tasks.map { it.listName })
        assertEquals(listOf("Empty", "Home", "Work"), lists.map { it.name })
        assertEquals(3, lists.map { it.colour }.distinct().size)
        val many = taskLists(emptyMap(), (1..LIST_PALETTE.size).map { "l$it" } + listOf(null, " "))
        assertEquals(LIST_PALETTE.size, many.map { it.colour }.distinct().size)
    }

    @Test
    fun `a list is made with its colour and hours, and not twice`() {
        val edit = listEdit(ListAction.Create("  Study\u0000 ", hours = ANY_TIME), stored, tasks)
        assertEquals("any", edit.settings["list:Study"])
        assertEquals(1, taskLists(stored + edit.settings, emptyList()).count { it.name == "Study" })
        listOf("", "  ", "\u0000", "home", "Inbox").forEach { name ->
            assertThrows(name, IllegalArgumentException::class.java) { listEdit(ListAction.Create(name), stored, tasks) }
        }
        assertThrows(IllegalArgumentException::class.java) { listEdit(ListAction.Create("A", "red"), stored, tasks) }
    }

    @Test
    fun `renaming carries the tasks, the colour and the hours`() {
        val edit = listEdit(ListAction.Change("Home", newName = "House"), stored, tasks)
        assertEquals(listOf("House", "House", "Work", null), apply(edit).map { it.listName })
        assertEquals("#1976D2", edit.settings["listcolour:House"])
        assertEquals("w", edit.settings["list:House"])
        assertEquals("", edit.settings["listcolour:Home"])
        assertEquals("", edit.settings["list:Home"])
        assertEquals(listOf("Empty", "House", "Work"),
            taskLists(stored + edit.settings, apply(edit).map { it.listName }).map { it.name })
    }

    @Test
    fun `changing only the colour keeps the hours and the tasks`() {
        val edit = listEdit(ListAction.Change("Home", colour = "#000000"), stored, tasks)
        assertEquals(mapOf("listcolour:Home" to "#000000"), edit.settings)
        assertEquals(emptyMap<String, Any>(), edit.tasks)
    }

    @Test
    fun `deleting a list moves its tasks or deletes the open ones`() {
        val kept = listEdit(ListAction.Delete("Home", ListFate.Move("Work")), stored, tasks)
        assertEquals(listOf("Work", "Work", "Work", null), apply(kept).map { it.listName })
        val gone = listEdit(ListAction.Delete("Home", ListFate.DeleteOpen), stored, tasks)
        assertEquals(listOf("1"), gone.delete)
        assertNull(apply(gone).single { it.id == "2" }.listName)
        assertEquals(listOf("Empty", "Work"),
            taskLists(stored + gone.settings, apply(gone).map { it.listName }).map { it.name })
        assertThrows(IllegalArgumentException::class.java) {
            listEdit(ListAction.Delete("Home", ListFate.Move("Home")), stored, tasks)
        }
        assertThrows(IllegalArgumentException::class.java) {
            listEdit(ListAction.Delete("Nowhere", ListFate.Move()), stored, tasks)
        }
    }

    @Test
    fun `recording keeps the colour shown, and never brings a deleted list back`() {
        val edit = listEdit(ListAction.Record, stored, tasks)
        assertEquals(setOf("listcolour:Work"), edit.settings.keys)
        assertEquals(1L, edit.stamp)
        assertEquals(taskLists(stored, tasks.map { it.listName }), taskLists(stored + edit.settings, tasks.map { it.listName }))
        assertEquals(emptyMap<String, String>(),
            listEdit(ListAction.Record, stored + ("listcolour:Work" to ""), tasks).settings)
    }

    @Test
    fun `names in use and default hours become lists once`() {
        val made = listsFromNames(mapOf("list:Quiet" to "any", "list:Gone" to ""), listOf("Home", "Home", null, ""))
        assertEquals(setOf("listcolour:Home", "listcolour:Quiet"), made.keys)
        assertEquals(emptyMap<String, String>(), listsFromNames(made, listOf("Home")))
    }
}
