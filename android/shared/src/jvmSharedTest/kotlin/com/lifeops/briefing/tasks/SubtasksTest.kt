package com.lifeops.briefing.tasks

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

    @Test fun `each step becomes a task the bigger one waits for`() {
        val (parent, outline, draft) = splitSteps(listOf(listed))
        assertEquals(listOf("Outline", "Draft"), listOf(outline.title, draft.title))
        assertEquals(listOf("local:books", outline.id, draft.id), dependencyIds(parent.dependenciesJson))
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
        assertTrue(nested.single { it.title == "Intro" }.id in dependencyIds(draft.dependenciesJson))
    }

    @Test fun `counts and repeating lists stay as they are`() {
        val kept = listOf(asUnits(essay, 3), listed.copy(recurrenceJson = """{"frequency":"weekly"}"""))
        assertEquals(kept, splitSteps(kept))
    }
}
