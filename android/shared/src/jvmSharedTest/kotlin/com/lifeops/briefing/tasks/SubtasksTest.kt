package com.lifeops.briefing.tasks

import com.lifeops.briefing.data.nextInstanceId
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.sync.materialize
import com.lifeops.briefing.sync.changes
import com.lifeops.briefing.NewStep
import com.lifeops.briefing.asSteps
import com.lifeops.briefing.asUnits
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.withItem
import com.lifeops.briefing.items
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtasksTest {
    private val essay = SyncTask("local:e", "Essay", 180 * 60_000L, earliestStartEpochMillis = 0,
        deadlineEpochMillis = 99_000, tags = listOf("school"), dependenciesJson = """["local:books"]""")
    private val listed = asSteps(essay, listOf(NewStep("Outline", 30), NewStep("Draft", 60)), byClaude = false)

    @Test fun `each step becomes a subtask of the bigger one`() {
        val (parent, outline, draft) = splitSteps(listOf(listed))
        assertEquals(listOf("Outline", "Draft"), listOf(outline.title, draft.title))
        assertEquals(listOf("local:books"), dependencyIds(parent.dependenciesJson))
        assertEquals(listOf(parent.id, parent.id), listOf(outline.parentId, draft.parentId))
        assertEquals(listOf(outline.id, draft.id), taskTree(listOf(parent, outline, draft)).children(parent.id))
        assertEquals(listOf("local:books"), dependencyIds(outline.dependenciesJson))
        assertEquals(30 * 60_000L, outline.estimatedDurationMillis)
        assertEquals(essay.deadlineEpochMillis, draft.deadlineEpochMillis)
        assertEquals(essay.tags, draft.tags)
        // The rest of the three hours stays on the task itself.
        assertEquals(90 * 60_000L, parent.estimatedDurationMillis)
        assertEquals(null, parent.shape)
        assertTrue(items(parent).isEmpty())
    }

    @Test fun `splitting again changes nothing and ids repeat across devices`() {
        val once = splitSteps(listOf(listed))
        assertEquals(once, splitSteps(once))
        assertEquals(once.map { it.id }, splitSteps(listOf(listed)).map { it.id })
    }

    @Test fun `a done step is a done task, and a subtask can have its own`() {
        val first = items(listed).first().id
        val split = splitSteps(listOf(listed.withItem(first, "done" to true)))
        assertEquals(listOf(false, true, false), split.map { it.completed })
        val nested = splitSteps(split.map {
            if (it.title == "Draft") asSteps(it, listOf(NewStep("Intro")), byClaude = false) else it
        })
        val draft = nested.single { it.title == "Draft" }
        assertEquals(draft.id, nested.single { it.title == "Intro" }.parentId)
    }

    @Test fun `counts stay as they are`() {
        val kept = listOf(asUnits(essay, 3))
        assertEquals(kept, splitSteps(kept))
    }

    @Test fun `each repeat gets new subtasks, which take no buffers`() {
        val weekly = listed.copy(dependenciesJson = "[]", bufferBeforeMinutes = 5, bufferAfterMinutes = 5,
            recurrenceJson = Recurrence(1, Recurrence.Unit.WEEK).toJson())
        val split = splitSteps(listOf(weekly))
        assertTrue(split.drop(1).all { it.bufferBeforeMinutes == 0 && it.bufferAfterMinutes == 0 })
        val ticked = split.map { if (it.id == weekly.id) it else it.copy(completed = true) }
        val done = completedWithRepeat(ticked, weekly.id, true, 1_000)
        val next = done.single { it.id == nextInstanceId(weekly.id) }
        val fresh = done.filter { it.parentId == next.id }
        assertEquals(listOf("Outline", "Draft"), fresh.map { it.title })
        assertTrue(fresh.none { it.completed || it.id in split.map(SyncTask::id) })
        // Reopening takes the untouched repeat back, subtasks and all.
        assertEquals(split.map { it.id }, completedWithRepeat(done, weekly.id, false, 2_000).map { it.id })
    }

    @Test fun `a device that splits later leaves a ticked subtask ticked`() {
        val log = changes(emptyList(), emptyList(), listOf(listed), "a", 10).toSet()
        val first = changes(log, listOf(listed), splitSteps(listOf(listed)), "phone", 20)
        val phone = log + first
        val tasks = materialize(phone)
        val ticked = phone + changes(phone, tasks, tasks.map { if (it.title == "Outline") it.copy(completed = true) else it }, "phone", 30)
        // The other computer has not heard of any of it yet.
        val late = changes(log, listOf(listed), splitSteps(listOf(listed)), "desk", 99)
        val both = materialize(ticked + late)
        assertTrue(both.single { it.title == "Outline" }.completed)
        assertEquals(3, both.size)
    }

    @Test fun `time tracked on a step goes with it`() {
        val id = items(listed).first().id
        val timed = listed.copy(spentJson = """{"s1":600000}""", partsJson = """{"s1":"#$id"}""")
        val (parent, outline) = splitSteps(listOf(timed))
        assertEquals(10 * 60_000L, outline.spentDurationMillis)
        // A session on a step finishes it.
        assertTrue(outline.completed)
        // Three hours, less ten minutes spent and an hour still to go on the other step.
        assertEquals(110 * 60_000L, parent.remainingDurationMillis)
    }

    @Test fun `a list given again adds only what is new`() {
        val once = splitSteps(listOf(listed))
        val again = asSteps(once[0], listOf(NewStep("outline"), NewStep("Proofread", 20)), byClaude = true)
        val twice = splitSteps(listOf(again) + once.drop(1))
        assertEquals(listOf("Essay", "Outline", "Draft", "Proofread"), twice.map { it.title })
    }

    @Test fun `ticking, reopening and ticking a repeat again keeps its subtasks`() {
        val weekly = listed.copy(dependenciesJson = "[]", recurrenceJson = Recurrence(1, Recurrence.Unit.WEEK).toJson())
        var tasks = splitSteps(listOf(weekly)).map { if (it.id == weekly.id) it else it.copy(completed = true) }
        var log = changes(emptyList(), emptyList(), tasks, "a", 10).toSet()
        for ((at, done) in listOf(20L to true, 30L to false, 40L to true)) {
            val after = completedWithRepeat(tasks, weekly.id, done, at)
            log = log + changes(log, tasks, after, "a", at)
            tasks = materialize(log)
        }
        assertEquals(6, tasks.size)
    }
}
