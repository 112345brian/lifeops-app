package com.lifeops.briefing.calendar

import com.lifeops.briefing.scheduling.TimeSpan
import java.time.LocalDate
import java.time.ZoneId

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

/** [days] whole days from [first]. */
fun allDaySpan(first: LocalDate, days: Int, zone: ZoneId): TimeSpan = TimeSpan(
    first.atStartOfDay(zone).toInstant(), first.plusDays(days.coerceAtLeast(1).toLong()).atStartOfDay(zone).toInstant(),
)
