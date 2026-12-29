package com.lifeops.briefing.calendar

import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.recurrenceFromRrule
import com.lifeops.briefing.scheduling.CalendarEvent
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.busyEvenings
import com.lifeops.briefing.scheduling.busySpans
import com.lifeops.briefing.scheduling.fits
import com.lifeops.briefing.scheduling.Due
import com.lifeops.briefing.sync.EventRequest
import com.lifeops.briefing.sync.withEventRequests
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Events with a location, repeat, all day and travel time, and how they count. */
class NewEventTest {
    private val zone = ZoneId.of("America/New_York")
    private fun at(local: String) = java.time.LocalDateTime.parse(local).atZone(zone).toInstant()
    private fun span(from: String, to: String) = TimeSpan(at(from), at(to))
    private val dentist = CalendarEvent(
        "Dentist", span("2026-12-28T18:00:00", "2026-12-28T19:00:00"), false, true, travelBefore = 30, travelAfter = 20,
        location = "Main St",
    )

    @Test
    fun `travel is busy time, but not of a free or all-day event`() {
        assertEquals(listOf(span("2026-12-28T17:30:00", "2026-12-28T19:20:00")), busySpans(listOf(dentist)))
        assertEquals(emptyList<TimeSpan>(), busySpans(listOf(dentist.copy(busy = false))))
        assertEquals(listOf(dentist.span), busySpans(listOf(dentist.copy(allDay = true))))
    }

    @Test
    fun `travel takes hours a task needed`() {
        val now = at("2026-12-28T17:00:00")
        val due = listOf(Due("a", Duration.ofHours(1), at("2026-12-28T20:00:00")))
        fun spare(event: CalendarEvent) = fits(due, now, WorkHours(Duration.ofHours(8)), zone, busySpans(listOf(event)))
            .getValue("a").spare
        val without = spare(dentist.copy(travelBefore = 0, travelAfter = 0))
        assertEquals(Duration.ofMinutes(50), without - spare(dentist))
    }

    @Test
    fun `travel can make an evening taken`() {
        val late = dentist.copy(span = span("2026-12-28T21:15:00", "2026-12-28T22:00:00"))
        assertEquals(setOf(LocalDate.parse("2026-12-28")), busyEvenings(listOf(late), zone))
    }

    @Test
    fun `an all-day span covers its days`() {
        assertEquals(span("2026-12-28T00:00:00", "2026-12-31T00:00:00"), allDaySpan(LocalDate.parse("2026-12-28"), 3, zone))
    }

    @Test
    fun `every repeat is one the app can read back`() {
        Repeat.entries.filter { it.rrule != null }.forEach {
            assertNotNull(it.label, recurrenceFromRrule(it.rrule, LocalDate.parse("2026-12-28"), zone))
        }
    }

    @Test
    fun `a request survives the trip, and an all-day one keeps its date`() {
        val timed = NewEvent("Dentist", dentist.span, location = "Main St", repeat = Repeat.WEEKLY, travelBefore = 30)
        val read = EventRequest.parse(EventRequest.add(7, timed, at = 1, zone = zone).toLine())!!
        assertEquals(timed, read.event(zone))
        assertEquals(7L, read.calendar)

        val trip = NewEvent("Trip", allDaySpan(LocalDate.parse("2026-12-28"), 2, zone), allDay = true, busy = false)
        val elsewhere = ZoneId.of("Asia/Tokyo")
        val there = EventRequest.parse(EventRequest.add(7, trip, at = 1, zone = zone).toLine())!!.event(elsewhere)
        assertEquals(allDaySpan(LocalDate.parse("2026-12-28"), 2, elsewhere), there.span)
    }

    @Test
    fun `lines that ask for something impossible are refused`() {
        val good = EventRequest.add(7, NewEvent("x", dentist.span), at = 1, zone = zone)
        listOf(
            good.copy(title = " "), good.copy(end = good.start), good.copy(travelBefore = -1),
            good.copy(travelAfter = MAX_TRAVEL + 1), good.copy(day = "soon", days = 1), good.copy(day = "2026-12-28", days = 0),
            good.copy(id = ""), good.copy(at = 0),
        ).forEach { assertNull(it.toString(), EventRequest.parse(it.toLine())) }
        listOf("", "{}", "[]", "not json", "{\"v\":\"moved\"}", good.toLine().replace("NEVER", "HOURLY"))
            .forEach { assertNull(it, EventRequest.parse(it)) }
    }

    private fun snapshot(events: List<CalendarEvent>) = PhoneSnapshot(
        100, BriefingState.empty(), NextTasksState(emptyList()), emptyList(), emptyList(),
        calendar = events, calendars = listOf(CalCalendar(3, "Home", true)),
    )

    @Test
    fun `the snapshot carries travel, location and calendars`() {
        val read = PhoneSnapshot.fromJson(snapshot(listOf(dentist)).toJson())
        assertEquals(listOf(dentist), read.calendar)
        assertEquals(listOf(CalCalendar(3, "Home", true)), read.calendars)
    }

    @Test
    fun `what was asked for counts until the phone's data is newer`() {
        val there = snapshot(listOf(dentist))
        val added = NewEvent("Class", span("2026-12-29T09:00:00", "2026-12-29T10:00:00"), travelBefore = 15)
        val asks = listOf(
            EventRequest.add(3, added, at = 200, zone = zone),
            EventRequest.travel("Dentist", dentist.span, 0, 45, at = 201),
        )
        val shown = there.withEventRequests(asks, zone)
        assertEquals(listOf("Dentist", "Class"), shown.calendar.map { it.title })
        assertEquals(0 to 45, shown.calendar[0].travelBefore to shown.calendar[0].travelAfter)
        assertEquals(
            listOf(span("2026-12-28T18:00:00", "2026-12-28T19:45:00"), span("2026-12-29T08:45:00", "2026-12-29T10:00:00")),
            shown.busyTime(),
        )
        assertEquals(there, there.copy(exportedAtEpochMillis = 100).withEventRequests(asks.map { it.copy(at = 50) }, zone))
    }
}
