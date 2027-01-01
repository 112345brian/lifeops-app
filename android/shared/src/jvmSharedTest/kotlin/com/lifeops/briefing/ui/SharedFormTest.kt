package com.lifeops.briefing.ui

import com.lifeops.briefing.calendar.postponed
import com.lifeops.briefing.calendar.CalItem
import com.lifeops.briefing.calendar.Choice
import com.lifeops.briefing.calendar.dropped
import com.lifeops.briefing.calendar.pins
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedFormTest {
    private val zone = ZoneId.of("UTC")
    private val fixed = Recurrence(1, Recurrence.Unit.DAY)
    private val habit = Recurrence(1, Recurrence.Unit.DAY, afterDone = true)

    private fun millis(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `taking a repeat off ends auto-ignore, and a one-off keeps it`() {
        assertFalse(savedIgnore(null, null, fixed.toJson(), stored = true))
        assertFalse(savedIgnore(true, null, fixed.toJson(), stored = true))
        assertTrue(savedIgnore(null, null, null, stored = true))
        // A rule the form cannot read is left alone, and so is its flag.
        assertTrue(savedIgnore(null, null, "{\"unit\":\"fortnight\"}", stored = true))
        assertFalse(savedIgnore(null, habit, fixed.toJson(), stored = true))
        assertTrue(savedIgnore(true, habit, fixed.toJson(), stored = true))
        assertTrue(savedIgnore(null, fixed, null, stored = false))
    }

    private val fields = FormFields(title = "Read", auto = true, wasAuto = true, minutes = 30)

    private fun draft(of: FormFields) = formDraft(of, HourSets())

    @Test
    fun `a form names what is wrong with it`() {
        assertNull(draft(fields).problem)
        assertNotNull(draft(fields.copy(title = "  ")).problem)
        assertNotNull(draft(fields.copy(minutes = 0)).problem)
        assertNotNull(draft(fields.copy(minutes = 525_601)).problem)
        assertNotNull(draft(fields.copy(repeat = fixed)).problem)
        assertNotNull(draft(fields.copy(hours = "nonsense")).problem)
        // Not given: learned.
        assertNull(draft(fields.copy(minutes = null)).problem)
        assertNull(draft(fields.copy(minutes = null)).minutes)
    }

    @Test
    fun `a fixed time takes its length from what is locked`() {
        val span = TimeSpan(java.time.Instant.EPOCH, java.time.Instant.EPOCH.plusSeconds(3600))
        val made = draft(fields.copy(auto = false, fixedPins = "[]", spans = listOf(span), spentMillis = 60_000, minutes = 0))
        assertEquals(61L, made.minutes)
        assertNull(made.problem)
        assertEquals("[]", made.lockTo)
    }

    @Test
    fun `turning auto-schedule off without a length locks the learned one`() {
        val now = LocalDateTime.parse("2027-01-04T10:00")
        val spans = pins(pinsWhenFixed(emptyList(), null, 45 * 60_000L, now, zone))
        assertEquals(Duration.ofMinutes(45), spans.single().duration)
    }

    private val rent = SyncTask(
        "rent", "Rent", 60_000, earliestStartEpochMillis = 0, deadlineEpochMillis = millis("2027-01-31T17:00"),
        recurrenceJson = Recurrence(1, Recurrence.Unit.MONTH, dayOfMonth = 31).toJson(),
    )

    private fun day(task: SyncTask) = Recurrence.parse(task.recurrenceJson)!!.dayOfMonth

    @Test
    fun `putting a monthly task off moves its day`() {
        assertEquals(15, day(postponed(rent, LocalDate.parse("2027-02-15"), zone)))
    }

    @Test
    fun `dropping a monthly task on an earlier day moves its day`() {
        val at = TimeSpan(
            java.time.Instant.ofEpochMilli(millis("2027-01-20T09:00")),
            java.time.Instant.ofEpochMilli(millis("2027-01-20T10:00")),
        )
        val item = CalItem("k", "Rent", at, task = rent)
        assertEquals(20, day(dropped(rent, item, at, Choice.BY_DATE, zone)))
    }

    private fun task(id: String, priority: Int = 0, done: Boolean = false, from: Long = 0, due: Long? = null) =
        SyncTask(id, id, 60_000, earliestStartEpochMillis = from, priority = priority, completed = done,
            deadlineEpochMillis = due)

    @Test
    fun `a list is headed by priority, with waiting and finished work apart`() {
        val ordered = listOf(task("low", -1), task("later", from = 9), task("done", done = true), task("asap", 2), task("soon", from = 5))
        val sections = taskSections(ordered, TaskView.All) { it.earliestStartEpochMillis == 0L }
        assertEquals(listOf("asap", "low"), sections.listed.map { it.id })
        assertEquals(
            listOf(ListRow.Heading(2, "Do ASAP"), ListRow.Open("asap"), ListRow.Heading(-1, "Low priority"), ListRow.Open("low")),
            sections.rows,
        )
        assertEquals(listOf("soon", "later"), sections.upcoming.map { it.id })
        assertEquals(listOf("done"), sections.finished.map { it.id })
        // Moves are worked out over every open task, whatever list is shown.
        val named = taskSections(ordered, TaskView.Named("x")) { true }
        assertEquals(4, named.listed.size)
        assertTrue(named.rows.isEmpty())
    }

    @Test
    fun `a drag past an earlier due date asks about it`() {
        val listed = listOf(task("a", due = 1000), task("b", due = 2000))
        val move = crossing(listed, Drop("b", null, "a", 0), 5)
        assertEquals(DueChange(1000), move.due)
        assertTrue("b" in move.changes)
        assertEquals(1000L, move.withDue(zone).getValue("b")(listed[1]).deadlineEpochMillis)
    }
}
