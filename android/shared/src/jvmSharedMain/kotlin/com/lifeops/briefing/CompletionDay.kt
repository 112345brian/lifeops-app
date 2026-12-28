package com.lifeops.briefing

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/** How far back the day picker goes, beyond the day the completion is already on. */
const val EARLIER_DAYS = 60L

/** "today", "yesterday", "Fri", "20 Dec". */
fun pastDayName(day: LocalDate, today: LocalDate): String {
    val short = "${day.dayOfMonth} ${day.month.getDisplayName(TextStyle.SHORT, Locale.US)}"
    return when (ChronoUnit.DAYS.between(day, today)) {
        0L -> "today"
        1L -> "yesterday"
        in 2L..6L -> day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)
        else -> if (day.year == today.year) short else "$short ${day.year}"
    }
}

fun doneText(day: LocalDate, today: LocalDate): String = "Done " + pastDayName(day, today)

/** Today first, then back; never a later day. */
fun pickerDays(current: LocalDate, today: LocalDate): List<LocalDate> {
    val oldest = minOf(current, today.minusDays(EARLIER_DAYS))
    return (0..ChronoUnit.DAYS.between(oldest, today)).map { today.minusDays(it) }
}

/** The same time of day on [to], but never later than [now]. */
fun movedMillis(from: Long, to: LocalDate, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
    val time = Instant.ofEpochMilli(from).atZone(zone).toLocalTime()
    return minOf(to.atTime(time).atZone(zone).toInstant().toEpochMilli(), now)
}
