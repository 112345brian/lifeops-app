package com.lifeops.briefing

import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.syncFits
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.eventMillis
import com.lifeops.briefing.ui.rankSign
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Issues 6, 10 and 18: the order of the sign, the budget before its window, and where an event row leads. */
class TodayIssueFixesTest {
    private val zone = ZoneId.of("UTC")
    private val day = LocalDate.of(2027, 1, 10)
    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant()

    @Test
    fun theTaskMissingTheMostTimeLeadsEvenOverAnOverdueOne() {
        fun task(id: String, minutes: Long, due: String) = SyncTask(
            id, id, minutes * 60_000L, earliestStartEpochMillis = 0, deadlineEpochMillis = at(due).toEpochMilli(),
        )
        val call = task("call", 15, "2027-01-10T09:00:00")
        val report = task("report", 12 * 60, "2027-01-11T00:00:00")
        val tasks = listOf(call, report)
        val now = at("2027-01-10T12:00:00")
        val fits = syncFits(tasks, WorkHours(Duration.ofHours(3)), now, zone)
        val sign = rankSign(emptyList(), tasks, fits, emptyList(), remote = false, now, zone)
        assertEquals(listOf("report", "call"), sign.items.map { it.title })
    }

    private fun cost(item: String, from: Int?, on: LocalDate = day, dollars: Int = 20) =
        PlannedCost(item, item, dollars, "Fun", on, from?.times(60))

    @Test
    fun todaysBudgetIsKnownBeforeItsWindowAndOnlyThen() {
        val costs = listOf(cost("e:show", 20), cost("e:tomorrow", 20, day.plusDays(1)), cost("e:free", 20, dollars = 0))
        assertEquals(listOf("e:show"), laterToday(costs, day.atTime(9, 0))?.events?.map { it.item })
        assertNull(tonight(costs, day.atTime(9, 0)))
        // From the window on, tonight() has it and it is no longer "later".
        assertNull(laterToday(costs, day.atTime(18, 0)))
        assertEquals(20, tonight(costs, day.atTime(18, 0))?.dollars)
        assertNull(laterToday(listOf(cost("e:allday", null)), day.atTime(9, 0)))
    }

    @Test
    fun anEventRowLeadsToItsStartOrItsDay() {
        assertEquals(at("2027-01-10T18:30:00").toEpochMilli(), eventMillis("2027-01-10T18:30:00", zone))
        assertEquals(at("2027-01-10T00:00:00").toEpochMilli(), eventMillis("2027-01-10", zone))
        assertNull(eventMillis("", zone))
        assertNull(eventMillis("soon", zone))
    }
}
