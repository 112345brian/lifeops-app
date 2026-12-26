package com.lifeops.briefing

import java.time.LocalDate
import java.time.LocalDateTime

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

fun routineSummary(timesPerWindow: Int, perDays: Int, status: RoutineStatus?, skipped: Boolean): RoutineSummary {
    fun days(n: Int) = if (n == 1) "1 day" else "$n days"
    val cadence = when {
        timesPerWindow > 1 -> "$timesPerWindow times in ${days(perDays)}"
        perDays == 1 -> "Every day"
        perDays == 7 -> "Every week"
        else -> "Every ${days(perDays)}"
    }
    val (aside, line) = when (status) {
        is RoutineStatus.Window -> "${status.timesThisWindow} of $timesPerWindow" to "$cadence."
        is RoutineStatus.SinceLast -> when (val since = status.daysSinceLast) {
            null -> "" to "$cadence, not logged yet."
            0 -> "" to "$cadence, done today."
            else -> "" to "$cadence, last done ${days(since)} ago."
        }
        null -> "" to "$cadence."
    }
    val overdue = (status as? RoutineStatus.SinceLast)?.daysSinceLast?.minus(perDays) ?: 0
    return when {
        skipped -> RoutineSummary(RoutineFlag.SKIPPED, "Skipped", aside, "Skipped, nothing counts against you.")
        status?.due == true && overdue > 0 -> RoutineSummary(RoutineFlag.LATE, "Late", days(overdue), line)
        status?.due == true -> RoutineSummary(RoutineFlag.DUE, "Due", aside, line)
        else -> RoutineSummary(RoutineFlag.OK, "On track", aside, line)
    }
}
