package com.lifeops.desktop

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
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
            deadlineEpochMillis = millis - day, priority = 2, listName = "Course"),
        SyncTask("local:2", "Read chapter 4", 60 * 60_000, earliestStartEpochMillis = 0,
            deadlineEpochMillis = millis + 3 * day, priority = 1, listName = "Course", notes = "Pages 80 to 110"),
        SyncTask("local:3", "Laundry", 30 * 60_000, earliestStartEpochMillis = 0),
        SyncTask("local:4", "Renew passport", 30 * 60_000, earliestStartEpochMillis = millis + 2 * day),
        SyncTask("local:5", "Call the bank", 15 * 60_000, earliestStartEpochMillis = 0, completed = true),
    )

    private val done = mutableListOf<Pair<String, Boolean>>()
    private val commands = object : TaskCommands {
        override fun add(title: String, minutes: Long?, due: String, priority: Int, kind: String,
            recurrenceJson: String?, availableFrom: String, listName: String, extras: TaskExtras) = Unit
        override fun edit(id: String, title: String, minutes: Long?, due: String, priority: Int, kind: String,
            availableFrom: String?, listName: String, extras: TaskExtras) = Unit
        override fun setCompleted(id: String, completed: Boolean) { done += id to completed }
        override fun delete(id: String) = Unit
        override fun logTime(id: String, minutes: Long) = Unit
        override fun startTimer(id: String) = Unit
        override fun stopTimer(id: String, part: String?, minutes: Long?) = Unit
        override fun fixLast(id: String, minutes: Long) = Unit
        override fun change(id: String, edit: (SyncTask) -> SyncTask) = Unit
        override fun finishItem(id: String, item: String) = Unit
        override fun undoBreakdown(id: String) = Unit
        override fun addAt(title: String, minutes: Long, locked: com.lifeops.briefing.scheduling.TimeSpan?) = Unit
    }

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
            var y = 60f
            while (done.isEmpty() && y < 700) screen.click(22f, y).also { y += 12f }
        }
        assertEquals(listOf("local:1" to true), done)
    }

    @Test
    fun `saving an untouched task keeps what it had`() {
        val task = SyncTask("local:9", "Read", 45 * 60_000, earliestStartEpochMillis = 0,
            deadlineEpochMillis = millis + day, priority = 1, kind = "reading", listName = "Course",
            wholeBlock = false, minimumBlockMillis = 20 * 60_000L)
        var saved: TaskFormResult? = null
        Screen(560, 1500) { TaskForm(task, emptyList(), HourSets(), listOf("Course"), {}) { saved = it } }.use {
            it.save("tasks-edit")
            // Save, top right.
            it.click(510f, 32f)
        }
        val result = saved!!
        assertEquals("Read", result.title)
        assertEquals(45L, result.minutes)
        assertEquals(dueText(millis + day), result.due)
        assertEquals(1, result.priority)
        assertEquals("reading", result.kind)
        assertEquals("Course", result.listName)
        assertNull(result.availableFrom)
        assertNull(result.extras.repeat)
        // A shortest block from elsewhere is left alone.
        assertNull(result.extras.minimumBlockMillis)
        assertNull(result.extras.wholeBlock)
    }

    @Test
    fun `a task's actions render`() {
        Screen(560, 760) {
            TaskPanel(tasks[1], tasks, commands, java.time.Instant.ofEpochMilli(millis), null, null, null,
                onSession = {}, onDelete = {})
        }.use { it.save("tasks-panel") }
    }

    @Test
    fun `saving the form keeps what synced in while it was open`() {
        val dir = File.createTempFile("form", "").also { it.delete(); it.mkdirs() }
        val store = TaskStore(dir)
        val opened = store.add("Read", 45, dueText(millis + day), priority = 1, listName = "Course")
        var saved: TaskFormResult? = null
        Screen(560, 1500) { TaskForm(opened, emptyList(), HourSets(), listOf("Course"), {}) { saved = it } }.use {
            it.frame()
            // The phone moves it while the form is open.
            store.edit(opened.id, due = dueText(millis + 5 * day), priority = 2, listName = "Home")
            it.click(510f, 32f)
        }
        val result = saved!!
        store.edit(opened.id, result.title, result.minutes, result.due, result.priority, result.kind,
            result.availableFrom, result.listName, extras = result.extras)
        val now = store.list().tasks.single()
        dir.deleteRecursively()
        assertEquals(dueText(millis + 5 * day), dueText(now.deadlineEpochMillis!!))
        assertEquals(2, now.priority)
        assertEquals("Home", now.listName)
    }
}
