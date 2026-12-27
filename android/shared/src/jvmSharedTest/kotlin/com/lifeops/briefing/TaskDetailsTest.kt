package com.lifeops.briefing

import com.lifeops.briefing.data.isUntouchedSuccessor
import com.lifeops.briefing.data.nextInstance
import com.lifeops.briefing.scheduling.Due
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.dayPlan
import com.lifeops.briefing.scheduling.fits
import com.lifeops.briefing.scheduling.toDue
import com.lifeops.briefing.sync.RoutineEdit
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.sync.changes
import com.lifeops.briefing.sync.materialize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

class TaskDetailsTest {
    private val task = SyncTask("a", "Visit", 3_600_000, earliestStartEpochMillis = 0)
    private val details = TaskDetails("Bring ID\nand keys", "Town hall", "#1976D2", 15, 30)

    private fun at(time: String) = Instant.parse("2026-12-28T$time:00Z")
    private val window = TimeSpan(at("09:00"), at("12:00"))
    private fun due(id: String, minutes: Long, before: Long = 0, after: Long = 0) = Due(
        id, Duration.ofMinutes(minutes), at("23:00"),
        bufferBefore = Duration.ofMinutes(before), bufferAfter = Duration.ofMinutes(after),
    )

    @Test
    fun `buffers count along a chain, in the day schedule and the fit check`() {
        val chain = listOf(due("b", 30, before = 15).copy(after = listOf("a")), due("a", 60, after = 30))
        assertEquals(
            listOf("a" to TimeSpan(at("09:00"), at("10:00")), "b" to TimeSpan(at("10:45"), at("11:15"))),
            dayPlan(chain, window, at("08:00")),
        )
        val verdicts = fits(chain, at("08:00"), WorkHours(Duration.ofHours(8)), ZoneOffset.UTC)
        assertEquals(Duration.ofMinutes(135), verdicts.getValue("b").needed)
    }

    @Test
    fun `typed values are cleaned`() {
        assertEquals(TaskDetails(), TaskDetails("  ", "\u0000", "puce", -5, 0).cleaned())
        assertEquals("#D32F2F", cleanColour(" red "))
        assertEquals("#ABCDEF", cleanColour("#abcdef"))
        assertNull(cleanColour(null))
        assertEquals(MAX_BUFFER_MINUTES, cleanBuffer(Int.MAX_VALUE))
        assertEquals(MAX_NOTES, cleanNotes("x".repeat(MAX_NOTES + 1))!!.length)
    }

    @Test
    fun `notes from html become text`() {
        assertEquals(
            "Call Alex\n- one\n- two\nsee (https://a.b) & more",
            plainNotes("<p>Call <b>Alex</b></p><ul><li>one</li><li>two</li></ul><p><a href=\"https://a.b\">see</a> &amp; more</p>")
                ?.replace("\n\n", "\n"),
        )
        assertEquals("a < b", plainNotes("a < b"))
        assertNull(plainNotes("<p></p>"))
        assertNull(plainNotes(null))
    }

    @Test
    fun `details travel between devices and clearing them travels too`() {
        val full = task.withDetails(details)
        val first = changes(emptyList(), emptyList(), listOf(full), "a", 10)
        val read = first.map { TaskOp.parse(it.toLine())!! }
        assertEquals(details, materialize(read).single().details)
        val cleared = changes(read, listOf(full), listOf(full.withDetails(TaskDetails())), "a", 20)
        assertEquals(TaskDetails(), materialize(read + cleared.map { TaskOp.parse(it.toLine())!! }).single().details)
    }

    @Test
    fun `a repeat keeps them, and editing one stops undo removing it`() {
        val done = task.withDetails(details).copy(recurrenceJson = """{"every":1,"unit":"day"}""", completed = true)
        val next = nextInstance(done, 0, ZoneOffset.UTC)!!
        assertEquals(details, next.details)
        assertTrue(isUntouchedSuccessor(done, next))
        assertFalse(isUntouchedSuccessor(done, next.copy(notes = "new")))
        assertFalse(isUntouchedSuccessor(done, next.copy(bufferAfterMinutes = 0)))
    }

    @Test
    fun `buffers count in the enough time check`() {
        val now = at("09:00")
        fun spare(vararg tasks: Due) =
            fits(tasks.toList(), now, WorkHours(Duration.ofHours(3)), ZoneOffset.UTC).getValue("a").spare
        assertEquals(spare(due("a", 60)) - Duration.ofMinutes(45), spare(due("a", 60, 15, 30)))
        val synced = task.copy(bufferBeforeMinutes = 15, bufferAfterMinutes = 30).toDue(at("23:00"), emptyList())
        assertEquals(Duration.ofMinutes(15), synced.bufferBefore)
        assertEquals(Duration.ofMinutes(30), synced.bufferAfter)
    }

    @Test
    fun `the day plan keeps buffers free`() {
        assertEquals(
            listOf("a" to TimeSpan(at("09:15"), at("10:15")), "b" to TimeSpan(at("10:45"), at("12:00"))),
            dayPlan(listOf(due("a", 60, 15, 30), due("b", 600)), window, at("08:00")),
        )
        // The buffer after has to fit before an event.
        val busy = listOf(TimeSpan(at("10:00"), at("11:00")))
        assertEquals(
            listOf("a" to TimeSpan(at("09:00"), at("09:30")), "a" to TimeSpan(at("11:00"), at("11:30"))),
            dayPlan(listOf(due("a", 60, after = 30)), window, at("08:00"), busy),
        )
    }

    @Test
    fun `another task's start does not split a buffered one`() {
        val later = due("b", 30).copy(earliest = at("10:00"))
        assertEquals(
            listOf("a" to TimeSpan(at("09:15"), at("11:15")), "b" to TimeSpan(at("11:30"), at("12:00"))),
            dayPlan(listOf(due("a", 120, 15, 15), later), window, at("08:00")),
        )
    }

    @Test
    fun `a routine window change is applied once and never over a newer one`() {
        val edit = RoutineEdit.new("car", "mon 18:00-07:00", "2027-01-04", at = 100)
        assertEquals(edit, RoutineEdit.parse(edit.toLine()))
        val applied = edit.applyTo("""{"floor":3}""")!!
        assertTrue("mon 18:00-07:00" in applied && "floor" in applied && "2027-01-04T00:00" in applied)
        assertNull(edit.applyTo(applied))
        assertNull(RoutineEdit.new("car", "", "", at = 50).applyTo(applied))
        val removed = RoutineEdit.new("car", "", "", at = 200).applyTo(applied)!!
        assertFalse("18:00" in removed || "not_before" in removed)
        assertNull(edit.applyTo("not json"))
        assertNull(RoutineEdit.parse("""{"v":"routine","id":"x","t":1,"routine":"car","window":"nonsense"}"""))
        assertNull(RoutineEdit.parse("""{"v":"ask","id":"x","t":1}"""))
        assertNull(TaskOp.parse(edit.toLine()))
    }
}
