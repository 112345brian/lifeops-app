package com.lifeops.briefing.ui

import com.lifeops.briefing.calendar.encodePins
import com.lifeops.briefing.calendar.pinned
import com.lifeops.briefing.calendar.unpinned
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.data.nextInstance
import com.lifeops.briefing.data.withLead
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.duplicated
import com.lifeops.briefing.tasks.parseQuickAdd
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskEditorLogicTest {
    private val zone = ZoneId.of("America/New_York")
    private val min = 60_000L

    private fun at(text: String, z: ZoneId = zone) = LocalDateTime.parse(text).atZone(z).toInstant().toEpochMilli()
    private fun local(millis: Long) = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(millis), zone)
    private fun span(from: String, to: String) =
        TimeSpan(java.time.Instant.ofEpochMilli(at(from)), java.time.Instant.ofEpochMilli(at(to)))

    private val daily = Recurrence(2, Recurrence.Unit.DAY, afterDone = true)

    /** What saving the "not before" choice writes: the start of the due day, turned into a lead. */
    private fun habit(rule: Recurrence, due: String): SyncTask {
        val opens = habitOpens(rule, LocalDateTime.parse(due), NextStart.NOT_BEFORE, NextStart.NEXT_DAY, null)
        val from = (opens as Opens.At).time.atZone(zone).toInstant().toEpochMilli()
        return SyncTask(
            "local:h", "Water plants", 30 * min, earliestStartEpochMillis = from, deadlineEpochMillis = at(due),
            recurrenceJson = withLead(rule.toJson(), from, at(due), zone),
        )
    }

    private fun assertNext(task: SyncTask, done: String, starts: String, due: String) {
        val next = nextInstance(task.copy(completed = true), at(done), zone)!!
        assertEquals("start after $done", LocalDateTime.parse(starts), local(next.earliestStartEpochMillis))
        assertEquals("due after $done", LocalDateTime.parse(due), local(next.deadlineEpochMillis!!))
    }

    @Test
    fun notBeforeOpensAtTheStartOfTheDueDay() {
        // 2027-01-05 is a Tuesday: nothing before Thursday 00:00.
        val task = habit(daily, "2027-01-05T17:00")
        assertNext(task, "2027-01-05T10:00", "2027-01-07T00:00", "2027-01-07T17:00")
        // Finished late, it counts from when it was done.
        assertNext(task, "2027-01-09T23:30", "2027-01-11T00:00", "2027-01-11T17:00")
        // And the one after keeps the rule.
        val second = nextInstance(task.copy(completed = true), at("2027-01-05T10:00"), zone)!!
        assertNext(second, "2027-01-08T08:00", "2027-01-10T00:00", "2027-01-10T17:00")
    }

    @Test
    fun notBeforeHoldsAcrossADaylightSavingChange() {
        // New York springs forward on 2027-03-14 and falls back on 2027-11-07.
        assertNext(habit(daily, "2027-03-12T17:00"), "2027-03-12T18:00", "2027-03-14T00:00", "2027-03-14T17:00")
        assertNext(habit(daily, "2027-11-05T23:59"), "2027-11-05T12:00", "2027-11-07T00:00", "2027-11-07T23:59")
    }

    @Test
    fun notBeforeWorksForWeeksAndMonths() {
        val weekly = Recurrence(2, Recurrence.Unit.WEEK, afterDone = true)
        assertNext(habit(weekly, "2027-01-05T09:30"), "2027-01-06T10:00", "2027-01-20T00:00", "2027-01-20T09:30")
        val monthly = Recurrence(1, Recurrence.Unit.MONTH, 5, afterDone = true)
        assertNext(habit(monthly, "2027-01-05T17:00"), "2027-01-31T10:00", "2027-02-28T00:00", "2027-02-28T17:00")
    }

    @Test
    fun fromTheNextDayIsTheDefault() {
        val task = SyncTask(
            "local:h", "Water plants", 30 * min, earliestStartEpochMillis = 0,
            deadlineEpochMillis = at("2027-01-05T17:00"), recurrenceJson = daily.toJson(),
        )
        assertNext(task, "2027-01-05T10:00", "2027-01-06T00:00", "2027-01-07T17:00")
    }

    @Test
    fun theStoredChoiceIsReadBack() {
        val due = LocalDateTime.parse("2027-01-05T17:00")
        assertEquals(NextStart.NEXT_DAY, nextStart(daily, due))
        assertEquals(NextStart.NOT_BEFORE, nextStart(daily.copy(leadMinutes = 17 * 60), due))
        assertEquals(NextStart.OTHER, nextStart(daily.copy(leadMinutes = 3 * 24 * 60), due))
        assertEquals(NextStart.OTHER, nextStart(daily.copy(afterDone = false), due))
        assertEquals(NextStart.OTHER, nextStart(null, due))
        // Due at midnight has no start of its day to open at.
        assertFalse(canWaitForTheDay(LocalDateTime.parse("2027-01-05T00:00")))
        assertTrue(canWaitForTheDay(due))
    }

    @Test
    fun savingOnlyMovesTheStartWhenSomethingWasChosen() {
        val due = LocalDateTime.parse("2027-01-05T17:00")
        val stored = daily.copy(leadMinutes = 17 * 60)
        val midnight = LocalDateTime.parse("2027-01-05T00:00")
        // Untouched: a postponed start stays.
        assertEquals(Opens.Keep, habitOpens(stored, due, null, NextStart.NOT_BEFORE, due))
        assertEquals(Opens.At(midnight), habitOpens(stored, due, NextStart.NOT_BEFORE, NextStart.NOT_BEFORE, due))
        // The due time moved: the start of the day follows it.
        assertEquals(Opens.At(midnight), habitOpens(stored, due.withHour(9), null, NextStart.NOT_BEFORE, due))
        assertEquals(Opens.Now, habitOpens(daily, due, NextStart.NEXT_DAY, NextStart.NOT_BEFORE, due))
        // Back to a fixed schedule: the habit's wait goes with it.
        assertEquals(Opens.Now, habitOpens(daily.copy(afterDone = false), due, null, NextStart.NOT_BEFORE, due))
        assertEquals(Opens.Keep, habitOpens(daily.copy(afterDone = false), due, null, NextStart.OTHER, due))
    }

    @Test
    fun theChoiceIsSaidInWords() {
        assertEquals("Every 2 days after I finish, not before then", habitSentence(daily, NextStart.NOT_BEFORE, true))
        assertEquals("Every 2 days after I finish, startable the next day", habitSentence(daily, NextStart.NEXT_DAY, true))
        val week = Recurrence(1, Recurrence.Unit.WEEK, afterDone = true)
        assertEquals("Every week after I finish, not before then", habitSentence(week, NextStart.NOT_BEFORE, true))
        // Without a due date nothing starts early.
        assertEquals("Every week after I finish, not before then", habitSentence(week, NextStart.NEXT_DAY, false))
        assertEquals("Not before 2 days have passed", notBeforeLabel(daily))
    }

    @Test
    fun autoIgnoreIsOnForAFixedScheduleAndOffForAHabit() {
        val fixed = daily.copy(afterDone = false)
        assertTrue(autoIgnore(null, fixed, null, stored = false))
        assertFalse(autoIgnore(null, daily, null, stored = false))
        assertFalse(autoIgnore(null, null, null, stored = false))
        // A stored choice stays until the kind of repeat changes.
        assertFalse(autoIgnore(null, fixed, fixed, stored = false))
        assertTrue(autoIgnore(null, daily, daily, stored = true))
        assertFalse(autoIgnore(null, daily, fixed, stored = true))
        assertTrue(autoIgnore(null, fixed, daily, stored = false))
        // What was picked wins.
        assertTrue(autoIgnore(true, daily, null, stored = false))
        assertFalse(autoIgnore(false, fixed, null, stored = true))
    }

    private val task = SyncTask("local:1", "Essay", 90 * min, earliestStartEpochMillis = 0)

    @Test
    fun autoScheduleIsOffOnceLockedTimesCoverTheWork() {
        assertTrue(isAutoScheduled(task))
        val part = task.copy(pinnedBlocksJson = encodePins(listOf(span("2027-01-05T09:00", "2027-01-05T09:30"))))
        assertTrue(isAutoScheduled(part))
        val all = task.copy(pinnedBlocksJson = encodePins(listOf(span("2027-01-05T09:00", "2027-01-05T10:30"))))
        assertFalse(isAutoScheduled(all))
    }

    @Test
    fun aFixedTimeSetsTheLengthSoNothingIsLeftToPlace() {
        val spent = 20 * min + 30_000
        val spans = listOf(span("2027-01-05T09:00", "2027-01-05T10:00"))
        val minutes = fixedMinutes(spent, spans)
        val saved = task.copy(
            estimatedDurationMillis = minutes * min, completedDurationMillis = spent,
            pinnedBlocksJson = encodePins(spans),
        )
        assertEquals(Duration.ZERO, saved.unpinned())
        assertEquals(1, saved.pinned.size)
    }

    @Test
    fun turningAutoScheduleOffKeepsTheScheduledBlocks() {
        val now = java.time.Instant.ofEpochMilli(at("2027-01-05T09:00", ZoneOffset.UTC))
        // Undated work that has waited long gets no time at all; this one is new.
        val fresh = task.copy(earliestStartEpochMillis = now.toEpochMilli())
        val blocks = scheduledSpans(
            fresh.id, listOf(fresh), emptyList(), WorkHours(Duration.ofHours(8)), now, ZoneOffset.UTC,
        )
        assertEquals(Duration.ofMinutes(90), blocks.fold(Duration.ZERO) { sum, it -> sum + it.duration })
        assertTrue(blocks.all { it.start >= now })
    }

    @Test
    fun withNothingScheduledAFixedTimeStartsAtTheNextQuarterHour() {
        val span = fallbackSpan(LocalDateTime.parse("2027-01-05T09:07"), 45, ZoneOffset.UTC)
        assertEquals(java.time.Instant.parse("2027-01-05T09:15:00Z"), span.start)
        assertEquals(Duration.ofMinutes(45), span.duration)
    }

    @Test
    fun aRepeatWithoutADueDateGetsToday() {
        assertEquals(LocalDateTime.parse("2027-01-05T23:59"), defaultRepeatDue(LocalDate.parse("2027-01-05")))
    }

    @Test
    fun aCopyStartsOverAsItsOwnTask() {
        val done = task.copy(
            completed = true, completedDurationMillis = 5 * min, spentJson = "{\"log:1\":60000}",
            sourceProvider = "flowsavvy", sourceId = "7", placedAfter = "[]", tags = listOf("Course"),
        )
        val copy = duplicated(done, "local:2")
        assertEquals("local:2", copy.id)
        assertEquals("Essay", copy.title)
        assertEquals("Course", copy.tags.firstOrNull())
        assertFalse(copy.completed)
        assertEquals(0, copy.spentDurationMillis)
        assertNull(copy.sourceId)
        assertNull(copy.sourceProvider)
        assertNull(copy.placedAfter)
    }

    @Test
    fun aTypedLineCanRepeatAfterItIsDone() {
        val read = parseQuickAdd("water plants every 2 days after done", LocalDateTime.parse("2027-01-05T09:00"))
        assertEquals("water plants", read.title)
        assertTrue(Recurrence.parse(read.repeat!!.toJson(null))!!.afterDone)
        assertEquals("Every 2 days after done", read.summary())
        assertFalse(parseQuickAdd("x every 2 days", LocalDateTime.parse("2027-01-05T09:00")).repeat!!.afterDone)
    }
}
