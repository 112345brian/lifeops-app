package com.lifeops.briefing

import com.lifeops.briefing.data.AttentionReason
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.scheduling.CalendarEvent
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.comingUp
import com.lifeops.briefing.scheduling.mergeCalendar
import com.lifeops.briefing.ui.MissingSource
import com.lifeops.briefing.ui.RoutineLane
import com.lifeops.briefing.ui.RowActions
import com.lifeops.briefing.ui.SignUpdate
import com.lifeops.briefing.ui.allCaughtUp
import com.lifeops.briefing.ui.reasonTaskId
import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TodayLogicTest {
    private val zone = ZoneId.of("UTC")
    private val now = LocalDateTime.parse("2026-12-27T12:00:00")

    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant()
    private fun event(title: String, start: String, allDay: Boolean = false) =
        CalendarEvent(title, TimeSpan(at(start), at(start).plusSeconds(3600)), allDay, true)

    @Test
    fun comingUpListsLaterDaysSoonestFirstAndARepeatOnce() {
        val coming = comingUp(
            listOf(
                event("Class", "2027-01-05T18:00:00"),
                event("Today", "2026-12-27T18:00:00"),
                event("Class", "2026-12-29T18:00:00"),
                event("Trip", "2026-12-28T00:00:00", allDay = true),
                event("Far off", "2027-02-01T10:00:00"),
            ),
            at("2026-12-27T12:00:00"), zone,
        )
        assertEquals(listOf("Trip", "Class"), coming.map { it.title })
        assertEquals("2026-12-29", coming[1].date)
        assertEquals("Tuesday", coming[1].weekday)
        assertEquals("2026-12-29T18:00:00", coming[1].start)
        assertNull(coming[0].start)
    }

    @Test
    fun anEventBothSourcesHaveIsOneEvent() {
        val merged = mergeCalendar(
            listOf(event("Dentist", "2026-12-29T09:00:00")),
            listOf(event(" dentist ", "2026-12-29T09:00:00"), event("Dinner", "2026-12-29T19:00:00")),
        )
        assertEquals(listOf("Dentist", "Dinner"), merged.map { it.title })
    }

    @Test
    fun flowSavvysFutureEventsAreKept() {
        fun item(type: String, title: String, start: String, end: String? = null, allDay: Boolean = false) =
            parseScheduleItem(JSONObject().put("itemType", type).put("title", title).put("startTime", start)
                .putOpt("endTime", end).put("allDay", allDay))
        val events = upcomingEventsFromSchedule(
            listOf(
                item("event", "Yesterday", "2026-12-26T10:00:00"),
                item("task", "A task", "2026-12-28T10:00:00"),
                item("event", "Exam", "2026-12-30T10:00:00", "2026-12-30T12:00:00"),
                item("event", "No end", "2026-12-28T10:00:00", "2026-12-28T10:00:00"),
                item("event", "Holiday", "2026-12-31T00:00:00", allDay = true),
            ),
            now, zone,
        )
        assertEquals(listOf("No end", "Exam", "Holiday"), events.map { it.title })
        assertEquals(at("2026-12-28T11:00:00"), events[0].span.end)
        assertEquals(at("2026-12-30T12:00:00"), events[1].span.end)
        assertEquals(at("2027-01-01T00:00:00"), events[2].span.end)

        val state = NextTasksState(tasks = emptyList(), upcoming = events)
        assertEquals(events, NextTasksState.fromJson(state.toJson()).upcoming)
    }

    @Test
    fun aTaskSplitIntoPartsIsListedOnce() {
        val parts = listOf("10", "14").map {
            parseScheduleItem(JSONObject().put("itemId", "7").put("itemType", "task").put("title", "Essay")
                .put("startTime", "2026-12-28T$it:00:00"))
        }
        assertEquals(listOf("7"), nextTasksFromSchedule(parts, now, n = 8).map { it.id })
    }

    @Test
    fun theSnapshotSaysWhetherThePhoneCalendarCouldBeRead() {
        val snapshot = PhoneSnapshot(1, BriefingState.empty(), NextTasksState.empty(), emptyList(), emptyList(), calendarOn = false)
        assertFalse(PhoneSnapshot.fromJson(snapshot.toJson()).calendarOn)
        val older = JSONObject(snapshot.toJson()).apply { remove("calendarOn") }
        assertTrue(PhoneSnapshot.fromJson(older.toString()).calendarOn)
    }

    @Test
    fun anUpdateGoesWithAgeAndWithItsTasks() {
        val hour = 60 * 60 * 1000L
        val about = SignUpdate("s", 0, "Move it.", listOf("a", "b"))
        assertTrue(about.current(setOf("b"), hour))
        assertFalse(about.current(setOf("c"), hour))
        assertFalse(about.current(setOf("b"), 24 * hour))
        assertTrue(about.copy(tasks = emptyList()).current(emptySet(), hour))
        assertEquals(about, SignUpdate.parse(JSONObject(about.toJson())))
        assertNull(SignUpdate.parse(JSONObject().put("asks", org.json.JSONArray())))
        assertNull(SignUpdate.parse(JSONObject().put("id", "s").put("at", 1).put("text", "  ")))
    }

    @Test
    fun aReasonFindsItsTask() {
        val tasks = listOf("1" to "Essay", "2" to "Essay draft", "3" to "")
        assertEquals("2", reasonTaskId("Overdue: Essay draft", tasks))
        assertEquals("1", reasonTaskId("Deadline risk: Essay (2h late)", tasks))
        assertEquals("1", reasonTaskId("Essay", tasks))
        assertNull(reasonTaskId("Essays", tasks))
        assertNull(reasonTaskId("3 tasks due today", tasks))
        assertNull(reasonTaskId("", tasks))
    }

    @Test
    fun allCaughtUpOnlyWhenEverythingWasSeenAndNothingIsLeft() {
        val none = BriefingState.empty()
        fun caught(
            loading: Boolean = false, notice: String? = null, missing: List<MissingSource> = emptyList(),
            briefing: BriefingState = none, nudges: List<String> = emptyList(), routines: List<RoutineLane> = emptyList(),
        ) = allCaughtUp(loading, notice, missing, briefing, nudges, routines)
        assertTrue(caught())
        assertTrue(caught(routines = listOf(RoutineLane("gym", "Gym", "Done", due = false))))
        assertFalse(caught(loading = true))
        assertFalse(caught(notice = "No summary yet."))
        assertFalse(caught(missing = listOf(MissingSource("Allow calendar", null))))
        assertFalse(caught(briefing = none.copy(reasons = listOf(AttentionReason("money", "watch", "Low", null, null)))))
        assertFalse(caught(nudges = listOf("Call home")))
        assertFalse(caught(routines = listOf(RoutineLane("gym", "Gym", "Due", RowActions(), due = true))))
    }
}
