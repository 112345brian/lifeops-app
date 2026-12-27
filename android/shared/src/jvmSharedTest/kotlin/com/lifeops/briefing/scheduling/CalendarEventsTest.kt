package com.lifeops.briefing.scheduling

import com.lifeops.briefing.data.TodayEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class CalendarEventsTest {
    private val zone = ZoneId.of("America/New_York")
    private val now = local("2026-12-26T09:00:00")

    private fun local(at: String) = java.time.LocalDateTime.parse(at).atZone(zone).toInstant()
    private fun utc(at: String) = Instant.parse(at).toEpochMilli()

    private fun event(title: String, from: String, to: String, busy: Boolean = true) =
        CalendarEvent(title, TimeSpan(local(from), local(to)), false, busy)

    private fun row(
        allDay: Boolean = false, availability: Int = 0, self: Int = 0, status: Int = 1,
        begin: String = "2026-12-26T00:00:00Z", end: String = "2026-12-27T00:00:00Z",
    ) = calendarEvent("x", utc(begin), utc(end), allDay, availability, self, status, zone)

    @Test
    fun `declined and cancelled rows are dropped and free ones are not busy`() {
        assertNull(row(self = 2))
        assertNull(row(status = 2))
        assertEquals(false, row(availability = 1)!!.busy)
        assertEquals(true, row(availability = 2)!!.busy)
    }

    @Test
    fun `an all-day row keeps its date west of UTC`() {
        val span = row(allDay = true)!!.span
        assertEquals(TimeSpan(local("2026-12-26T00:00:00"), local("2026-12-27T00:00:00")), span)
    }

    @Test
    fun `zero-length rows stay valid`() {
        val at = "2026-12-26T15:00:00Z"
        assertEquals(Duration.ofMinutes(1), row(begin = at, end = at)!!.span.duration)
        assertEquals(Duration.ofDays(1), row(allDay = true, begin = "2026-12-26T00:00:00Z", end = "2026-12-26T00:00:00Z")!!.span.duration)
    }

    @Test
    fun `today lists what has not ended, all-day without a time`() {
        val events = listOf(
            event("done", "2026-12-26T07:00:00", "2026-12-26T08:00:00"),
            event("overnight", "2026-12-25T23:00:00", "2026-12-26T10:00:00"),
            event("tomorrow", "2026-12-27T00:00:00", "2026-12-27T01:00:00"),
            row(allDay = true)!!,
        )
        assertEquals(
            listOf(TodayEvent("overnight", "2026-12-25T23:00:00"), TodayEvent("x", null)),
            todayEvents(events, now, zone),
        )
    }

    @Test
    fun `an event both sources have is shown once`() {
        val shown = listOf(TodayEvent("Dentist", "2026-12-26T11:00:00"))
        val phone = listOf(TodayEvent(" dentist ", "2026-12-26T11:00"), TodayEvent("Lunch", "2026-12-26T10:00:00"), TodayEvent("Holiday", null))
        assertEquals(listOf("Lunch", "Dentist", "Holiday"), mergeTodayEvents(shown, phone).map { it.title })
        assertEquals(shown, mergeTodayEvents(shown, emptyList()))
    }

    @Test
    fun `rules see each date a long event covers`() {
        val trip = event("Trip", "2026-12-26T20:00:00", "2026-12-29T00:00:00")
        assertEquals(
            listOf("2026-12-26", "2026-12-27", "2026-12-28"),
            ruleCalendarEvents(listOf(trip), LocalDate.parse("2026-12-26"), 14, zone).map { it.date },
        )
    }

    @Test
    fun `only busy events take the evening`() {
        val events = listOf(
            event("dinner", "2026-12-26T19:00:00", "2026-12-26T20:00:00"),
            event("day", "2026-12-27T09:00:00", "2026-12-27T18:00:00"),
            event("free", "2026-12-28T19:00:00", "2026-12-28T20:00:00", busy = false),
        )
        assertEquals(setOf(LocalDate.parse("2026-12-26")), busyEvenings(events, zone))
    }

    @Test
    fun `a full day offers less and a short appointment does not`() {
        val due = listOf(Due("a", Duration.ofHours(3), local("2026-12-28T00:00:00")))
        fun spare(vararg events: CalendarEvent) =
            fits(due, now, WorkHours(Duration.ofHours(3)), zone, busySpans(events.toList())).getValue("a").spare
        assertEquals(Duration.ofHours(3), spare())
        assertEquals(Duration.ofHours(3), spare(event("dentist", "2026-12-26T11:00:00", "2026-12-26T12:00:00")))
        // 09:00-22:00 is left today and 12 h of it are taken.
        assertEquals(Duration.ofHours(1), spare(event("shift", "2026-12-26T09:00:00", "2026-12-26T21:00:00")))
        assertEquals(Duration.ZERO, spare(event("away", "2026-12-27T00:00:00", "2026-12-28T00:00:00")))
    }

    @Test
    fun `the day plan works around events`() {
        val window = TimeSpan(local("2026-12-26T09:00:00"), local("2026-12-26T13:00:00"))
        val busy = busySpans(listOf(event("call", "2026-12-26T10:00:00", "2026-12-26T11:00:00")))
        val plan = dayPlan(listOf(Due("a", Duration.ofMinutes(90), Instant.MAX), Due("b", Duration.ofHours(3), Instant.MAX)), window, now, busy)
        assertEquals(
            listOf(
                "a" to TimeSpan(local("2026-12-26T09:00:00"), local("2026-12-26T10:00:00")),
                "a" to TimeSpan(local("2026-12-26T11:00:00"), local("2026-12-26T11:30:00")),
                "b" to TimeSpan(local("2026-12-26T11:30:00"), local("2026-12-26T13:00:00")),
            ),
            plan,
        )
    }
}
