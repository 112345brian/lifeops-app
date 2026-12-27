package com.lifeops.briefing

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

enum class RoutineFlag { LATE, DUE, SKIPPED, OK }

/** The words a routine is shown with, on its card and in Today's list. */
data class RoutineSummary(val flag: RoutineFlag, val label: String, val aside: String, val line: String)

/**
 * A skip hides "due" without counting as done: for a once-a-period routine it
 * covers that period, for a several-times routine (gym) only the day it was
 * made. A completion on or after the skip's day wins. Timestamps are ISO local.
 */
fun isSkipped(timesPerWindow: Int, perDays: Int, skips: List<String>, done: List<String>, now: LocalDateTime): Boolean {
    fun days(values: List<String>) = values.mapNotNull { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }
    val last = days(skips).maxOrNull() ?: return false
    if (days(done).any { it >= last }) return false
    val from = if (timesPerWindow > 1) now.toLocalDate() else now.toLocalDate().minusDays(perDays.coerceAtLeast(1) - 1L)
    return last >= from
}

/**
 * [line] is only how often: "Daily", "Weekly", "4× a week". An unusual interval
 * says when it is next instead, or how long it is when that cannot be known.
 */
fun routineSummary(
    timesPerWindow: Int,
    perDays: Int,
    status: RoutineStatus?,
    skipped: Boolean,
    lastDone: LocalDate? = null,
    today: LocalDate = LocalDate.now(),
): RoutineSummary {
    fun days(n: Int) = if (n == 1) "1 day" else "$n days"
    val since = (status as? RoutineStatus.SinceLast)?.daysSinceLast
    val aside = if (status is RoutineStatus.Window) "${status.timesThisWindow} of $timesPerWindow" else ""
    val line = when {
        timesPerWindow > 1 -> "$timesPerWindow× " + when (perDays) {
            1 -> "a day"
            7 -> "a week"
            else -> "in ${days(perDays)}"
        }
        perDays == 1 -> "Daily"
        perDays == 7 -> "Weekly"
        else -> {
            val last = since?.let { today.minusDays(it.toLong()) } ?: lastDone
            val neverDone = status is RoutineStatus.SinceLast && since == null
            when {
                skipped || (last == null && !neverDone) -> "Every ${days(perDays)}"
                else -> "Next " + dayName(maxOf(today, last?.plusDays(perDays.toLong()) ?: today), today)
            }
        }
    }
    val overdue = since?.minus(perDays) ?: 0
    return when {
        skipped -> RoutineSummary(RoutineFlag.SKIPPED, "Skipped", aside, line)
        status?.due == true && overdue > 0 -> RoutineSummary(RoutineFlag.LATE, "Late", days(overdue), line)
        status?.due == true -> RoutineSummary(RoutineFlag.DUE, "Due", aside, line)
        else -> RoutineSummary(RoutineFlag.OK, "On track", aside, line)
    }
}

private fun dayName(day: LocalDate, today: LocalDate): String = when (ChronoUnit.DAYS.between(today, day)) {
    0L -> "today"
    1L -> "tomorrow"
    in 2L..6L -> day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)
    else -> "${day.dayOfMonth} ${day.month.getDisplayName(TextStyle.SHORT, Locale.US)}"
}
