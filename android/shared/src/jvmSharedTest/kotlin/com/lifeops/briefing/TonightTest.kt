package com.lifeops.briefing

import com.lifeops.briefing.sync.SyncTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class TonightTest {
    private val day = LocalDate.of(2027, 1, 10)
    private fun at(hour: Int, minute: Int = 0, plus: Long = 0) = day.plusDays(plus).atTime(hour, minute)
    private fun cost(item: String, dollars: Int, from: Int?, to: Int? = null) = PlannedCost(
        item, item, dollars, "Fun", day, from?.times(60), endMinute = to?.times(60),
    )

    @Test
    fun aConcertNightShowsFromSixToMidnight() {
        val concert = listOf(cost("e:concert", 120, 20, 22))
        assertNull(tonight(concert, at(17, 59)))
        assertEquals("Budget for tonight", tonight(concert, at(18))?.title)
        assertEquals(120, tonight(concert, at(23, 59))?.dollars)
        assertNull(tonight(concert, at(0, plus = 1)))
    }

    @Test
    fun aLateOneRunsPastMidnightAndADayOneSaysToday() {
        assertEquals(10, tonight(listOf(cost("e:late", 10, 23, 25)), at(2, 59, plus = 1))?.dollars)
        val lunch = listOf(cost("e:lunch", 30, 12, 13))
        assertEquals("Budget for today", tonight(lunch, at(10))?.title)
        assertNull(tonight(lunch, at(15)))
        // Recorded before ends were kept.
        assertEquals(30, tonight(listOf(cost("e:old", 30, 12)), at(15, 59))?.dollars)
        assertEquals(5, tonight(listOf(cost("e:allday", 5, null)), at(0, 1))?.dollars)
    }

    @Test
    fun eventsInTheWindowAddUpAndNoAmountShowsNothing() {
        val costs = listOf(cost("e:dinner", 40, 18, 19), cost("e:concert", 80, 20, 22), cost("e:free", 0, 20))
        val shown = tonight(costs, at(18, 30))!!
        assertEquals(120, shown.dollars)
        assertEquals(listOf("e:dinner", "e:concert"), shown.events.map { it.item })
        assertNull(tonight(listOf(cost("e:free", 0, 20)), at(20)))
        assertNull(tonight(emptyList(), at(20)))
    }

    @Test
    fun theNextChangeIsTheNextStartOrEnd() {
        val costs = listOf(cost("e:concert", 80, 20, 22))
        assertEquals(at(18), nextTonightChange(costs, at(9)))
        assertEquals(at(0, plus = 1), nextTonightChange(costs, at(18)))
        assertNull(nextTonightChange(costs, at(1, plus = 1)))
    }

    @Test
    fun aTaskWithNoDateIsNotTonights() {
        fun task(id: String, due: Long?) = SyncTask(id, id, 1, earliestStartEpochMillis = 0, deadlineEpochMillis = due)
        val due = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val values = listOf(cost("t:dated", 10, null), cost("t:undated", 10, null)).associate(::costChange)
        val found = datedCosts(values, listOf(task("dated", due), task("undated", null)), at(12), ZoneOffset.UTC)
        assertEquals(listOf("t:dated"), found.map { it.item })
    }
}
