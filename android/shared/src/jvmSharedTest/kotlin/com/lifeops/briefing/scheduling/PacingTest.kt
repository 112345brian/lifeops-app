package com.lifeops.briefing.scheduling

import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.paceWords
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PacingTest {
    private val start = LocalDate.parse("2027-01-01")
    private fun day(n: Int) = LocalDate.parse("2027-01-%02d".format(n))
    private fun hours(h: Long) = Duration.ofHours(h)
    private val every: (LocalDate) -> Boolean = { true }

    private fun pace(done: Long, today: Int, total: Long = 19, due: Int = 22): Pace? =
        pace(hours(total), hours(done), start, day(due), day(today), 1, every)

    @Test
    fun theTargetLeavesAFewDaysBeforeTheDueDay() {
        assertEquals(day(19), paceTarget(start, day(22), 1))
        assertEquals(day(5), paceTarget(start, day(7), 1))
        // Never more than half of what there is.
        assertEquals(day(2), paceTarget(start, day(2), 5))
        assertEquals(start, paceTarget(start, start, 1))
    }

    @Test
    fun aDayTakesTheRestSpreadOverTheDaysLeft() {
        val min = Duration.ofMinutes(15)
        assertEquals(Duration.ofMinutes(105), dayShare(hours(30), 19, min))
        // Never a sliver, and never a sliver left over.
        assertEquals(Duration.ofMinutes(30), dayShare(hours(2), 19, min))
        assertEquals(hours(1), dayShare(hours(1), 2, hours(1)))
    }

    @Test
    fun nothingIsBehindOnTheFirstDayAndTheNextCheckpointIsAWeekOn() {
        val first = pace(done = 0, today = 1)!!
        assertEquals(Duration.ZERO, first.behind)
        assertEquals(day(7), first.by)
        assertEquals(hours(7), first.byWork)
    }

    @Test
    fun doneBelowTheExpectedShareIsBehind() {
        // Nine of the nineteen working days are over.
        assertEquals(hours(4), pace(done = 5, today = 10)!!.behind)
        assertEquals(Duration.ZERO, pace(done = 9, today = 10)!!.behind)
        assertEquals(Duration.ZERO, pace(done = 12, today = 10)!!.behind)
    }

    @Test
    fun pastTheTargetAllOfItIsExpectedByTheDueDay() {
        val late = pace(done = 10, today = 21)!!
        assertEquals(hours(9), late.behind)
        assertEquals(day(22), late.by)
        assertEquals(hours(19), late.byWork)
    }

    @Test
    fun aBiggerEstimateKeepsTheStartAndTarget() {
        val bigger = pace(done = 9, today = 10, total = 38)!!
        assertEquals(hours(9), bigger.behind)
        assertEquals(day(16), bigger.by)
    }

    @Test
    fun daysWithoutWorkExpectNothing() {
        val off = pace(hours(10), Duration.ZERO, start, day(13), day(6), 1) { it.dayOfMonth > 5 }!!
        assertEquals(Duration.ZERO, off.behind)
    }

    @Test
    fun noPaceForWhatIsDoneEmptyOrPastDue() {
        assertNull(pace(done = 19, today = 10))
        assertNull(pace(done = 0, today = 10, total = 0))
        assertNull(pace(done = 0, today = 23))
        assertNull(pace(hours(5), Duration.ZERO, start, day(9), day(3), 1) { false })
    }

    private fun task(minutes: Long, due: String? = "2027-01-23T00:00:00Z", spent: Long = 0) = SyncTask(
        "a", "Essay", minutes * 60_000, completedDurationMillis = spent * 60_000,
        earliestStartEpochMillis = java.time.Instant.parse("2027-01-01T08:00:00Z").toEpochMilli(),
        deadlineEpochMillis = due?.let { java.time.Instant.parse(it).toEpochMilli() },
    )

    private fun paceOf(task: SyncTask, today: Int = 10) =
        taskPace(task, WorkHours(hours(8)), day(today), ZoneOffset.UTC)

    @Test
    fun onlyALongDatedTaskTheUserSizedHasAPace() {
        assertEquals(day(16), paceOf(task(1800))!!.by)
        assertNull(paceOf(task(240)))
        assertNull(paceOf(task(1800, due = null)))
        assertNull(paceOf(task(1800).copy(estimateGuessed = true)))
        assertNull(paceOf(task(1800).copy(noOwnWork = true)))
        assertNull(paceOf(task(1800).copy(completed = true)))
        // A day of less than two hours makes a shorter task long.
        assertEquals(day(16), taskPace(task(180), WorkHours(hours(1)), day(10), ZoneOffset.UTC)!!.by)
    }

    @Test
    fun thePaceStartsWhenTheTaskWasMade() {
        val made = java.time.Instant.parse("2027-01-10T08:00:00Z").toEpochMilli()
        assertEquals(Duration.ZERO, paceOf(task(1800).copy(createdAtEpochMillis = made))!!.behind)
    }

    @Test
    fun theLineSaysWhereToBeAndHowFarBehind() {
        assertEquals("7 h by Thu", paceWords(Pace(day(7), hours(7), Duration.ZERO), start))
        assertEquals("12 h by today · 4 h behind", paceWords(Pace(start, hours(12), hours(4)), start))
    }

    @Test
    fun `a task and its subtasks are paced as one`() {
        val due = task(0).deadlineEpochMillis
        val whole = SyncTask("w", "Essay", 0, noOwnWork = true, deadlineEpochMillis = due, earliestStartEpochMillis = 0)
        val parts = (1..4).map {
            SyncTask("p$it", "Part $it", 2 * 3_600_000L, estimateGuessed = false, deadlineEpochMillis = due,
                earliestStartEpochMillis = 0, parentId = "w")
        }
        val all = listOf(whole.copy(estimateGuessed = false)) + parts
        assertTrue(isPaced(all.first(), Duration.ofHours(8), all))
        assertTrue(parts.none { isPaced(it, Duration.ofHours(8), all) })
    }
}
