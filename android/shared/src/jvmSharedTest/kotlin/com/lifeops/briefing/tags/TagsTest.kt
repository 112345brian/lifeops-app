package com.lifeops.briefing.tags

import com.lifeops.briefing.scheduling.hourSets
import com.lifeops.briefing.scheduling.nameChange
import com.lifeops.briefing.scheduling.tagHoursChange
import com.lifeops.briefing.scheduling.weekChange
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.sync.changes
import com.lifeops.briefing.sync.materialize
import com.lifeops.briefing.tasks.parseQuickAdd
import com.lifeops.briefing.tasks.takeTags
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class TagsTest {

    private fun task(id: String, vararg tags: String, priority: Int = 0, source: Int = PRIORITY_AUTO,
        guessed: Boolean = true, completed: Boolean = false) =
        SyncTask(id, "Task $id", 30 * 60_000, earliestStartEpochMillis = 0, priority = priority,
            prioritySource = source, estimateGuessed = guessed, completed = completed, tags = tags.toList())

    private val stored = mapOf(
        "listcolour:School" to "#111111", "tagpriority:School" to "1", "taglength:School" to "45",
        "listcolour:Chores" to "#222222", "tagpriority:Chores" to "-1", "taglength:Chores" to "10",
    )

    @Test
    fun `names are cleaned and kept once whatever their case`() {
        assertNull(cleanTag("  "))
        assertNull(cleanTag("\u0000"))
        assertNull(cleanTag("#"))
        assertNull(cleanTag(null))
        assertEquals("a b", cleanTag(" #a\nb "))
        assertEquals(MAX_TAG_NAME, cleanTag("x".repeat(500))!!.length)
        assertEquals(listOf("School"), cleanTags(listOf("School", "school", "", null)))
        assertEquals(listOf("School"), matchTags(listOf("SCHOOL"), listOf("School")))
        assertEquals(listOf("a", "b"), decodeTags(encodeTags(listOf("a", "b"))))
        assertNull(encodeTags(emptyList()))
        assertEquals(emptyList<String>(), decodeTags(null))
    }

    @Test
    fun `the tag added first wins, and what the item set wins over both`() {
        val filled = task("1", "Chores", "School").withTagDefaults(stored)
        assertEquals(-1, filled.priority)
        assertEquals(10 * 60_000L, filled.estimatedDurationMillis)
        val own = task("2", "School", priority = 2, guessed = false).withTagDefaults(stored)
        assertEquals(2, own.priority)
        assertEquals(30 * 60_000L, own.estimatedDurationMillis)
        assertEquals(0, task("3", "School", source = PRIORITY_PICKED).withTagDefaults(stored).priority)
        assertEquals(0, task("4", "School", completed = true).withTagDefaults(stored).priority)
    }

    @Test
    fun `changing or dropping a tag moves what took its priority`() {
        val filled = task("1", "School").withTagDefaults(stored)
        assertEquals(PRIORITY_FROM_TAG, filled.prioritySource)
        assertEquals(2, filled.withTagDefaults(stored + ("tagpriority:School" to "2")).priority)
        val bare = filled.copy(tags = emptyList()).withTagDefaults(stored)
        assertEquals(0, bare.priority)
        assertEquals(PRIORITY_AUTO, bare.prioritySource)
    }

    @Test
    fun `a priority changed by hand is the user's`() {
        val filled = task("1", "School").withTagDefaults(stored)
        val dragged = ownPriority(filled, filled.copy(priority = 0))
        assertEquals(PRIORITY_PICKED, dragged.prioritySource)
        assertEquals(0, dragged.withTagDefaults(stored).priority)
        assertEquals(filled, ownPriority(filled, filled))
    }

    @Test
    fun `renaming carries the settings and deleting only untags`() {
        val tasks = listOf(task("1", "School", "Chores"))
        val renamed = tagEdit(TagAction.Change("School", newName = "Uni"), stored, tasks)
        assertEquals(listOf("Uni", "Chores"), renamed.tasks.getValue("1")(tasks[0]).tags)
        assertEquals("1", renamed.settings["tagpriority:Uni"])
        assertEquals("45", renamed.settings["taglength:Uni"])
        assertEquals("", renamed.settings["listcolour:School"])
        val deleted = tagEdit(TagAction.Delete("School"), stored, tasks)
        assertEquals(listOf("Chores"), deleted.tasks.getValue("1")(tasks[0]).tags)
        assertEquals("", deleted.settings["taglength:School"])
        assertThrows(IllegalArgumentException::class.java) {
            tagEdit(TagAction.Change("School", newName = "chores"), stored, tasks)
        }
        assertThrows(IllegalArgumentException::class.java) { tagEdit(TagAction.Delete("Gone"), stored, tasks) }
        assertThrows(IllegalArgumentException::class.java) {
            tagEdit(TagAction.Create("New", minutes = MAX_TAG_MINUTES + 1), stored, tasks)
        }
    }

    @Test
    fun `hours come from the first tag that has any`() {
        val sets = hourSets(nameChange("w", "Work") + weekChange("w", "mon 09:00-10:00") +
            nameChange("e", "Eve") + weekChange("e", "mon 19:00-20:00") +
            tagHoursChange("School", "w") + tagHoursChange("Chores", "e"))
        assertEquals("@e", sets.windowsFor(null, listOf("Bare", "Chores", "School"))?.key)
        assertEquals("@w", sets.windowsFor(null, listOf("School", "Chores"))?.key)
        assertEquals("@e", sets.windowsFor("@e", listOf("School"))?.key)
    }

    @Test
    fun `a typed line takes its tags`() {
        val now = LocalDateTime.parse("2027-01-04T09:00")
        val read = parseQuickAdd("essay #school #School", now)
        assertEquals("essay", read.title)
        assertEquals(listOf("school"), read.tags)
        assertEquals("fix issue #3", parseQuickAdd("fix issue #3", now).title)
        assertEquals("#school", parseQuickAdd("#school", now).title)
        assertEquals("" to emptyList<String>(), takeTags(""))
        assertEquals("Lab" to listOf("school"), takeTags(" Lab  #school "))
    }

    @Test
    fun `a device that still has lists moves a task between them and keeps other tags`() {
        val made = changes(emptyList(), emptyList(), listOf(task("t", "School", "Chores")), "new", 100)
        val moved = made + TaskOp("old", 200, "t", mapOf("listName" to "Home"))
        assertEquals(listOf("Home", "Chores"), materialize(moved).single().tags)
        val out = moved + TaskOp("old", 300, "t", mapOf("listName" to null))
        assertEquals(listOf("Chores"), materialize(out).single().tags)
        val first = listOf(TaskOp("old", 1, "u", mapOf("title" to "A", "estimatedDurationMillis" to 60_000L,
            "earliestStartEpochMillis" to 0L, "listName" to "Home")))
        assertEquals(listOf("Home"), materialize(first).single().tags)
    }

    @Test
    fun `a priority from an older device is the user's`() {
        val filled = task("t", "School").withTagDefaults(stored)
        val made = changes(emptyList(), emptyList(), listOf(filled), "new", 100)
        val lowered = materialize(made + TaskOp("old", 200, "t", mapOf("priority" to 0L))).single()
        assertEquals(PRIORITY_PICKED, lowered.prioritySource)
        assertEquals(0, lowered.withTagDefaults(stored).priority)
    }

    @Test
    fun `old lists become tags that keep their colour`() {
        val made = tagsFromNames(mapOf("list:Gym" to "w", "listcolour:Home" to "#123456"), listOf("Home", null, "Work"))
        assertEquals(setOf("listcolour:Gym", "listcolour:Work"), made.keys)
    }
}
