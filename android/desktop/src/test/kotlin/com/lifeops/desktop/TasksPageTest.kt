@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.lifeops.desktop

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.LifeOpsTheme
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

class TasksPageTest {
    private val zone = ZoneId.systemDefault()
    // Ahead of the real clock, which the form reads for "can be started".
    private val now = LocalDateTime.now().plusDays(1).withHour(12).withMinute(0).withSecond(0).withNano(0)
    private val millis = now.atZone(zone).toInstant().toEpochMilli()
    private val day = 86_400_000L

    private val tasks = listOf(
        SyncTask("local:1", "Submit essay", 90 * 60_000, earliestStartEpochMillis = 0,
            // Moves on by itself, so no "Missed" card shifts the rows the drags below aim at.
            deadlineEpochMillis = millis - day, priority = 2, tags = listOf("Course"), dropIfMissed = true),
        SyncTask("local:2", "Read chapter 4", 60 * 60_000, earliestStartEpochMillis = 0,
            deadlineEpochMillis = millis + 3 * day, priority = 1, tags = listOf("Course"), notes = "Pages 80 to 110"),
        SyncTask("local:3", "Laundry", 30 * 60_000, earliestStartEpochMillis = 0),
        SyncTask("local:4", "Renew passport", 30 * 60_000, earliestStartEpochMillis = millis + 2 * day),
        SyncTask("local:5", "Call the bank", 15 * 60_000, earliestStartEpochMillis = 0, completed = true),
    )

    private val done = mutableListOf<Pair<String, Boolean>>()
    private var changed = tasks
    private val commands = object : TaskCommands {
        override fun add(title: String, minutes: Long?, due: String, priority: Int, kind: String,
            recurrenceJson: String?, availableFrom: String, tags: List<String>, extras: TaskExtras) = Unit
        override fun edit(id: String, title: String, minutes: Long?, due: String, priority: Int, kind: String,
            availableFrom: String?, tags: List<String>, extras: TaskExtras) = Unit
        override fun setCompleted(id: String, completed: Boolean) { done += id to completed }
        override fun delete(id: String) = Unit
        override fun logTime(id: String, minutes: Long) = Unit
        override fun startTimer(id: String) = Unit
        override fun stopTimer(id: String, part: String?, minutes: Long?) = Unit
        override fun fixLast(id: String, minutes: Long) = Unit
        override fun change(id: String, edit: (SyncTask) -> SyncTask) {
            changed = changed.map { if (it.id == id) edit(it) else it }
        }
        override fun finishItem(id: String, item: String) = Unit
        override fun remember(made: List<com.lifeops.briefing.taste.Choice>) = Unit
        override fun undoBreakdown(id: String) = Unit
    }

    private val CHAPTER = 343f
    private val LAUNDRY = 452f

    private class Screen(width: Int, height: Int, content: @Composable () -> Unit) : AutoCloseable {
        private var time = 0L
        private val scene = ImageComposeScene(width, height, Density(1f)) { LifeOpsTheme { Surface { content() } } }

        fun frame() = scene.render(16_000_000L.let { time += it; time })

        fun click(x: Float, y: Float) {
            for (type in listOf(PointerEventType.Move, PointerEventType.Press, PointerEventType.Release)) {
                scene.sendPointerEvent(type, Offset(x, y), timeMillis = time / 1_000_000)
                frame()
            }
            repeat(30) { frame() }
        }

        /** Holds at [from] for [holdMillis], then moves to [to] and lets go. */
        fun drag(from: Offset, to: Offset, holdMillis: Long) {
            fun send(type: PointerEventType, at: Offset) {
                scene.sendPointerEvent(type, at, timeMillis = time / 1_000_000)
                frame()
            }
            repeat(5) { frame() }
            send(PointerEventType.Move, from)
            send(PointerEventType.Press, from)
            Thread.sleep(holdMillis)
            repeat((holdMillis / 16).toInt()) { frame() }
            for (step in 1..30) send(PointerEventType.Move, from + (to - from) * (step / 30f))
            repeat(30) { frame() }
            send(PointerEventType.Release, to)
            repeat(30) { Thread.sleep(16); frame() }
        }

        fun save(name: String) {
            repeat(30) { frame() }
            val png = frame().encodeToData(EncodedImageFormat.PNG)!!.bytes
            assertTrue(png.size > 1_000)
            File("build/screens").apply { mkdirs() }.resolve("$name.png").writeBytes(png)
        }

        override fun close() = scene.close()
    }

    @Composable
    private fun Page() = PlanInline { TasksPage(tasks, commands, WorkHours(java.time.Duration.ofHours(3)), java.time.Instant.ofEpochMilli(millis)) }

    @Test
    fun `the list and the add form render`() {
        Screen(900, 760) { Page() }.use {
            it.save("tasks-list")
            // The add button, bottom right.
            it.click(864f, 724f)
            it.save("tasks-add")
        }
    }

    @Test
    fun `a task's circle finishes it`() {
        Screen(900, 760) { Page() }.use { screen ->
            screen.frame()
            // Down the column of circles until one answers.
            // From below the view chips, one of which would swap the list for a view.
            var y = 200f
            while (done.isEmpty() && y < 700) screen.click(22f, y).also { y += 12f }
        }
        assertEquals(listOf("local:1" to true), done)
    }

    // Down the page: "Do ASAP" and the essay, "High priority" and the chapter, "Normal" and the laundry.
    @Test
    fun `holding a task and dragging it up moves it and takes that heading's priority`() {
        Screen(900, 760) { Page() }.use {
            it.save("tasks-before-drag")
            it.drag(Offset(300f, LAUNDRY), Offset(300f, CHAPTER - 20), 900)
            it.save("tasks-after-drag")
        }
        val laundry = changed.first { it.id == "local:3" }
        assertEquals(1, laundry.priority)
        assertEquals("[\"local:1\"]", laundry.placedAfter)
        assertTrue(done.isEmpty())
        assertTrue(changed.filter { it.id != "local:3" }.all { it.placedAfter == null })
    }

    @Test
    fun `a swipe is still done and moves nothing`() {
        Screen(900, 760) { Page() }.use {
            // Rows move once the verdicts are in.
            repeat(30) { _ -> it.frame() }
            it.drag(Offset(300f, LAUNDRY), Offset(700f, LAUNDRY), 0)
        }
        assertEquals(listOf("local:3" to true), done)
        assertEquals(tasks, changed)
    }

    private fun press(label: String, content: @Composable () -> Unit) = runComposeUiTest {
        setContent { LifeOpsTheme { content() } }
        onNodeWithText(label).performClick()
        waitForIdle()
    }

    @Test
    fun `saving an untouched task keeps what it had`() {
        val task = SyncTask("local:9", "Read", 45 * 60_000, earliestStartEpochMillis = 0,
            deadlineEpochMillis = millis + day, priority = 1, kind = "reading", tags = listOf("Course"),
            wholeBlock = false, minimumBlockMillis = 20 * 60_000L)
        var saved: TaskFormResult? = null
        Screen(560, 1500) { TaskForm(task, emptyList(), HourSets(), listOf("Course"), {}) { saved = it } }.use {
            it.save("tasks-edit")
        }
        press("Save") { TaskForm(task, emptyList(), HourSets(), listOf("Course"), {}) { saved = it } }
        val result = saved!!
        assertEquals("Read", result.title)
        assertEquals(45L, result.minutes)
        assertEquals(dueText(millis + day), result.due)
        assertEquals(1, result.priority)
        assertEquals("reading", result.kind)
        assertEquals("Course", result.tags.firstOrNull())
        assertNull(result.availableFrom)
        assertNull(result.extras.repeat)
        // A shortest block from elsewhere is left alone.
        assertNull(result.extras.minimumBlockMillis)
        assertNull(result.extras.wholeBlock)
    }

    @Test
    fun `an untouched habit keeps its wait and its locked times`() {
        val due = millis + 3 * day
        val habit = SyncTask("local:9", "Water", 10 * 60_000, earliestStartEpochMillis = 0,
            deadlineEpochMillis = due, recurrenceJson = "{\"every\":2,\"unit\":\"day\",\"from\":\"done\"}")
        var saved: TaskFormResult? = null
        Screen(340, 1600) { TaskForm(habit, emptyList(), HourSets(), emptyList(), {}, scheduled = { emptyList() }) { saved = it } }.use {
            it.save("tasks-habit")
        }
        press("Save") { TaskForm(habit, emptyList(), HourSets(), emptyList(), {}, scheduled = { emptyList() }) { saved = it } }
        val result = saved!!
        assertNull(result.availableFrom)
        assertNull(result.extras.pins)
        assertEquals(false, result.extras.dropIfMissed)
    }

    @Test
    fun `saving a one-off keeps it ignored`() {
        val late = SyncTask("local:9", "Late", 10 * 60_000, earliestStartEpochMillis = 0,
            deadlineEpochMillis = millis + day, dropIfMissed = true)
        var saved: TaskFormResult? = null
        press("Save") { TaskForm(late, emptyList(), HourSets(), emptyList(), {}, scheduled = { emptyList() }) { saved = it } }
        assertEquals(true, saved!!.extras.dropIfMissed)
    }

    @Test
    fun `a task's actions render`() {
        Screen(560, 760) {
            TaskPanel(tasks[1], tasks, commands, java.time.Instant.ofEpochMilli(millis), null, null, null,
                onSession = {})
        }.use { it.save("tasks-panel") }
    }

    @Test
    fun `saving the form keeps what synced in while it was open`() {
        val dir = File.createTempFile("form", "").also { it.delete(); it.mkdirs() }
        val store = TaskStore(dir)
        val opened = store.add("Read", 45, dueText(millis + day), priority = 1, tags = listOf("Course"))
        var saved: TaskFormResult? = null
        runComposeUiTest {
            setContent { LifeOpsTheme { TaskForm(opened, emptyList(), HourSets(), listOf("Course"), {}) { saved = it } } }
            waitForIdle()
            // The phone moves it while the form is open.
            store.edit(opened.id, due = dueText(millis + 5 * day), priority = 2, tags = listOf("Home"))
            onNodeWithText("Save").performClick()
        }
        val result = saved!!
        store.edit(opened.id, result.title, result.minutes, result.due, result.priority, result.kind,
            result.availableFrom, result.tags, extras = result.extras)
        val now = store.list().tasks.single()
        dir.deleteRecursively()
        assertEquals(dueText(millis + 5 * day), dueText(now.deadlineEpochMillis!!))
        assertEquals(2, now.priority)
        assertEquals("Home", now.tags.firstOrNull())
    }
}
