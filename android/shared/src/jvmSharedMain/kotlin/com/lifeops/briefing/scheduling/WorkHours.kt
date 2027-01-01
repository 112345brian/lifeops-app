package com.lifeops.briefing.scheduling

import com.lifeops.briefing.calendar.DAY_FROM
import com.lifeops.briefing.calendar.DAY_UNTIL
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime

/**
 * How much time each day has for tasks: [perDay], unless the weekday is set in
 * [weekly]. A date in [daysOff] has none. Kept on the device it is set on.
 */
data class WorkHours(
    val perDay: Duration,
    val weekly: Map<DayOfWeek, Duration> = emptyMap(),
    val daysOff: Set<LocalDate> = emptySet(),
    /** Named scheduling hours, synced apart from the above; not in [encode]. */
    val sets: HourSets = HourSets(),
    /** The part of the day a task is planned in where no scheduling hours are
     * set. Kept on the device, and not in [encode]. */
    val dayFrom: LocalTime = DAY_FROM,
    val dayUntil: LocalTime = DAY_UNTIL,
) {
    fun on(date: LocalDate): Duration = if (date in daysOff) Duration.ZERO else weekly[date.dayOfWeek] ?: perDay

    /** Changes the maximum for every weekday not given its own. */
    fun withEveryDay(time: Duration): WorkHours = copy(perDay = time, weekly = weekly.filterValues { it != time })

    /** The weekdays and days off as stored text; [perDay] is stored on its own. */
    fun encode(): String =
        weekly.entries.sortedBy { it.key }.joinToString(",") { "${it.key.value}=${it.value.toMinutes()}" } +
            ";" + daysOff.sorted().joinToString(",")

    /** Sets a weekday; the same as [perDay] goes back to following it. */
    fun withDay(day: DayOfWeek, time: Duration): WorkHours =
        copy(weekly = if (time == perDay) weekly - day else weekly + (day to time))
}

/** Reads [WorkHours.encode] back. What cannot be read is left out, not fatal. */
fun workHours(perDay: Duration, stored: String?): WorkHours {
    val parts = stored.orEmpty().split(";")
    val weekly = parts[0].split(",").mapNotNull { entry ->
        val day = entry.substringBefore("=").toIntOrNull()?.takeIf { it in 1..7 } ?: return@mapNotNull null
        val minutes = entry.substringAfter("=", "").toLongOrNull()?.takeIf { it in 0..1440 } ?: return@mapNotNull null
        DayOfWeek.of(day) to Duration.ofMinutes(minutes)
    }.toMap()
    val off = parts.getOrNull(1).orEmpty().split(",")
        .mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }.toSet()
    return WorkHours(perDay, weekly, off)
}
