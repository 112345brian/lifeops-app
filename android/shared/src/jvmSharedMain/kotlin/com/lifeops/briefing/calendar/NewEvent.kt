package com.lifeops.briefing.calendar

import com.lifeops.briefing.scheduling.TimeSpan
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** How often a new event comes back. The phone's calendar makes the occurrences from [rrule]. */
enum class Repeat(val label: String, val rrule: String?) {
    NEVER("Never", null),
    DAILY("Daily", "FREQ=DAILY"),
    WEEKDAYS("Weekdays", "FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR"),
    WEEKLY("Weekly", "FREQ=WEEKLY"),
    FORTNIGHTLY("Every 2 weeks", "FREQ=WEEKLY;INTERVAL=2"),
    MONTHLY("Monthly", "FREQ=MONTHLY"),
    YEARLY("Yearly", "FREQ=YEARLY"),
}

/** The most travel time one side of an event can have, in minutes. */
const val MAX_TRAVEL = 24 * 60

/**
 * An event to add to a calendar. An all-day one runs from local midnight to
 * local midnight and has no travel time.
 */
data class NewEvent(
    val title: String,
    val span: TimeSpan,
    val allDay: Boolean = false,
    val location: String = "",
    val repeat: Repeat = Repeat.NEVER,
    val travelBefore: Int = 0,
    val travelAfter: Int = 0,
    val busy: Boolean = true,
    val tags: List<String> = emptyList(),
)

/** When an event starts, from what the device calendar stores: an all-day one is kept as the UTC
 * midnight of its date, and starts at the local one. */
fun storedStart(millis: Long, allDay: Boolean, zone: ZoneId): Instant = Instant.ofEpochMilli(millis).let {
    if (!allDay) it else it.atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(zone).toInstant()
}

/** [days] whole days from [first]. */
fun allDaySpan(first: LocalDate, days: Int, zone: ZoneId): TimeSpan = TimeSpan(
    first.atStartOfDay(zone).toInstant(), first.plusDays(days.coerceAtLeast(1).toLong()).atStartOfDay(zone).toInstant(),
)
