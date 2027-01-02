package com.lifeops.briefing.data

import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.duplicated
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "N times in every M days", the cadence routines had and repeats did not. */
class TimesInDaysTest {
    private val zone = ZoneOffset.UTC
    private val gym = Recurrence(7, Recurrence.Unit.DAY, afterDone = true, times = 4)

    private fun day(n: Int) = LocalDate.of(2027, 1, n)
    private fun at(n: Int, hour: Int = 12) = day(n).atTime(hour, 0).toInstant(zone).toEpochMilli()
    private fun task(rule: Recurrence = gym, due: Long? = null) = SyncTask(
        "local:gym", "Gym", 3_600_000, earliestStartEpochMillis = 0, deadlineEpochMillis = due,
        recurrenceJson = rule.toJson(),
    )

    private fun finish(task: SyncTask, n: Int) = nextInstance(task.copy(completed = true), at(n), zone)
    private fun done(task: SyncTask) = Recurrence.parse(task.recurrenceJson)!!.doneOn

    @Test fun `it survives being written and read`() {
        val rule = gym.copy(doneOn = setOf(day(1), day(3)))
        assertEquals(rule, Recurrence.parse(rule.toJson()))
    }

    @Test fun `several times only means something for days counted from done`() {
        assertEquals(1, Recurrence.parse("""{"every":7,"unit":"day","times":4}""")!!.times)
        assertEquals(1, Recurrence.parse("""{"every":1,"unit":"week","from":"done","times":4}""")!!.times)
        assertEquals(1, Recurrence.parse("""{"every":7,"unit":"day","from":"done","times":0}""")!!.times)
        assertNull(Recurrence.parse("""{"every":7,"unit":"day","from":"done","times":4,"doneOn":["soon"]}"""))
    }

    @Test fun `it opens the next day while some are owed, then when the oldest leaves`() {
        var task = task()
        for (n in listOf(1, 2, 4)) {
            task = finish(task, n)!!
            assertEquals(at(n + 1, 0), task.earliestStartEpochMillis)
        }
        task = finish(task, 5)!!
        assertEquals(at(8, 0), task.earliestStartEpochMillis)
        assertEquals(setOf(day(1), day(2), day(4), day(5)), done(task))
        task = finish(task, 8)!!
        assertEquals(at(9, 0), task.earliestStartEpochMillis)
        assertEquals(setOf(day(2), day(4), day(5), day(8)), done(task))
    }

    @Test fun `old days are dropped and one day counts once`() {
        val first = finish(task(), 1)!!
        assertEquals(setOf(day(1)), done(finish(first, 1)!!))
        assertEquals(setOf(day(20)), done(finish(first, 20)!!))
    }

    @Test fun `an unfinished one has no next`() {
        assertNull(nextInstance(task(), at(3), zone))
    }

    @Test fun `a due time moves to the day it opens, whatever lead it had`() {
        val next = finish(task(gym.copy(leadMinutes = 60), due = at(1, 18)), 1)!!
        assertEquals(at(2, 18), next.deadlineEpochMillis)
        assertEquals(at(2, 0), next.earliestStartEpochMillis)
    }

    @Test fun `the series end and the excepted days still hold`() {
        val counted = finish(task(gym.copy(count = 2)), 1)!!
        assertEquals(1, Recurrence.parse(counted.recurrenceJson)!!.count)
        assertNull(finish(counted, 2))
        assertNull(finish(task(gym.copy(until = day(1))), 1))
        assertEquals(at(3, 0), finish(task(gym.copy(except = setOf(day(2)))), 1)!!.earliestStartEpochMillis)
    }

    @Test fun `undo still knows its own successor`() {
        val done = task().copy(completed = true)
        assertTrue(isUntouchedSuccessor(done, nextInstance(done, at(1), zone)!!))
    }

    @Test fun `a copy starts with nothing done, and both still repeat`() {
        val copy = duplicated(finish(task(), 1)!!, "local:again")
        assertEquals(emptySet<LocalDate>(), done(copy))
        assertTrue(copy.isRepeating)
    }

    @Test fun `one time is an ordinary repeat again`() {
        val plain = gym.copy(doneOn = setOf(day(1))).timesPer(1)
        assertEquals(1, plain.times)
        assertTrue(plain.doneOn.isEmpty())
        assertNotNull(Recurrence.parse(plain.toJson()))
    }

    @Test fun `only a task with a readable rule repeats`() {
        assertTrue(task().isRepeating)
        for (json in listOf(null, "", "{}", "nonsense")) assertFalse(task().copy(recurrenceJson = json).isRepeating)
    }
}
