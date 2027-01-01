package com.lifeops.briefing.ui

import com.lifeops.briefing.calendar.Repeat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId

/** What the form's Event switch puts in the calendar. */
class EventDraftTest {
    private val zone = ZoneId.of("UTC")
    private val start = LocalDateTime.of(2027, 1, 4, 10, 0)

    @Test
    fun `starts at the next whole hour and lasts an hour`() {
        val draft = EventDraft.at(LocalDateTime.of(2027, 1, 4, 9, 20))
        assertEquals(start, draft.start)
        assertEquals(start.plusHours(1), draft.end)
    }

    @Test
    fun `a timed event keeps its times, place and repeat`() {
        val event = EventDraft(start, start.plusMinutes(90), repeat = Repeat.WEEKLY).toEvent(" Seminar ", " Room 1 ", zone)!!
        assertEquals("Seminar", event.title)
        assertEquals("Room 1", event.location)
        assertEquals(Duration.ofMinutes(90), event.span.duration)
        assertEquals(Repeat.WEEKLY, event.repeat)
        assertEquals(true, event.busy)
    }

    @Test
    fun `an all day event counts its last day and is free`() {
        val event = EventDraft(start, start.plusDays(1), allDay = true).toEvent("Trip", "", zone)!!
        assertEquals(Duration.ofDays(2), event.span.duration)
        assertEquals(false, event.busy)
    }

    @Test
    fun `an end before the start is refused`() {
        assertNull(EventDraft(start, start).toEvent("x", "", zone))
        assertNull(EventDraft(start, start.minusDays(1), allDay = true).toEvent("x", "", zone))
    }
}
