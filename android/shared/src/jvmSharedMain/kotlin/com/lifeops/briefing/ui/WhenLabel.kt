package com.lifeops.briefing.ui

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.util.Locale

private val TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
private val WEEKDAY = DateTimeFormatter.ofPattern("EEE", Locale.US)
private val MONTH_DAY = DateTimeFormatter.ofPattern("MMM d", Locale.US)

/**
 * "1:00 PM" for today, "Tomorrow 1:00 PM", "Sat 1:00 PM" within the week,
 * otherwise "Jan 3, 1:00 PM". Anything that is not an ISO local date or
 * date-time is shown unchanged rather than dropped.
 */
fun whenLabel(iso: String, today: LocalDate = LocalDate.now()): String {
    val at: LocalDateTime?
    val date: LocalDate
    try {
        at = if (iso.length > 10) LocalDateTime.parse(iso.take(19)) else null
        date = at?.toLocalDate() ?: LocalDate.parse(iso)
    } catch (e: DateTimeParseException) {
        return iso
    }
    val time = at?.format(TIME)
    val day = when (ChronoUnit.DAYS.between(today, date)) {
        0L -> if (time == null) "Today" else return time
        1L -> "Tomorrow"
        in 2L..6L -> date.format(WEEKDAY)
        else -> return listOfNotNull(date.format(MONTH_DAY), time).joinToString(", ")
    }
    return listOfNotNull(day, time).joinToString(" ")
}
