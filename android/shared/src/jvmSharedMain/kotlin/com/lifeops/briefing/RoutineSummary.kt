package com.lifeops.briefing

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

enum class RoutineFlag { LATE, DUE, SKIPPED, DONE, OK }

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

/** The day of the skip that is still in force, or null. */
fun skippedOn(timesPerWindow: Int, perDays: Int, skips: List<String>, done: List<String>, now: LocalDateTime): LocalDate? =
    if (!isSkipped(timesPerWindow, perDays, skips, done, now)) null
    else skips.mapNotNull { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }.maxOrNull()

/** Today's list has one column for what a card shows as label and aside. */
val RoutineSummary.laneState: String
    get() = when (flag) {
        RoutineFlag.LATE -> "$aside late"
        RoutineFlag.DONE -> if (aside.isEmpty()) label else "$label, $aside"
        RoutineFlag.OK -> aside.ifEmpty { label }
        else -> label
    }

/**
 * [line] is only how often: "Daily", "Weekly", "4× a week". An unusual interval
 * says when it is next instead (nothing while still loading).
 */
fun routineSummary(
    timesPerWindow: Int,
    perDays: Int,
    status: RoutineStatus?,
    skipped: Boolean,
    doneDays: Set<LocalDate> = emptySet(),
    today: LocalDate = LocalDate.now(),
    skippedOn: LocalDate? = null,
): RoutineSummary {
    fun days(n: Int) = if (n == 1) "1 day" else "$n days"
    val since = (status as? RoutineStatus.SinceLast)?.daysSinceLast
    val aside = if (status is RoutineStatus.Window) "${status.timesThisWindow} of $timesPerWindow" else ""
    val lastDone = doneDays.maxOrNull()
    // When an unusual interval comes round again; a skip puts it off a full interval.
    fun next(): String {
        if (status == null) return ""
        val from = if (timesPerWindow > 1) {
            // Due again once the oldest of the last [timesPerWindow] sessions leaves the period.
            doneDays.sortedDescending().getOrNull(timesPerWindow - 1).takeUnless { status.due }
        } else {
            lastDone ?: since?.let { today.minusDays(it.toLong()) }
        }
        var day = from?.plusDays(perDays.toLong()) ?: today
        if (skipped && timesPerWindow == 1) day = maxOf(day, (skippedOn ?: today).plusDays(perDays.toLong()))
        return "Next " + dayName(maxOf(today, day), today)
    }
    val line = when {
        timesPerWindow > 1 && perDays == 7 -> "$timesPerWindow× a week"
        timesPerWindow > 1 && perDays == 1 -> "$timesPerWindow× a day"
        timesPerWindow == 1 && perDays == 1 -> "Daily"
        timesPerWindow == 1 && perDays == 7 -> "Weekly"
        else -> next()
    }
    // A several-times-a-day routine can still be due after one session.
    val doneToday = lastDone == today && !(perDays == 1 && timesPerWindow > 1 && status?.due == true)
    val overdue = since?.minus(perDays) ?: 0
    return when {
        skipped -> RoutineSummary(RoutineFlag.SKIPPED, "Skipped", aside, line)
        doneToday -> RoutineSummary(RoutineFlag.DONE, doneText(today, today), aside, line)
        status?.due == true && overdue > 0 -> RoutineSummary(RoutineFlag.LATE, "Late", days(overdue), line)
        status?.due == true -> RoutineSummary(RoutineFlag.DUE, "Due", aside, line)
        else -> RoutineSummary(RoutineFlag.OK, "On track", aside, line)
    }
}

/** A card's heading while it is due and not yet late: the stretch there is still
 * time in. A since-last routine in that state is due on the day itself. */
fun dueHeading(status: RoutineStatus?, perDays: Int): String = when {
    status is RoutineStatus.SinceLast || perDays <= 1 -> "Today"
    perDays == 7 -> "This week"
    else -> "This period"
}

/** A rule script's own word for the state, and its own date for the next time. */
fun RoutineSummary.withRule(label: String?, next: LocalDate?, today: LocalDate = LocalDate.now()): RoutineSummary {
    val dated = if (next == null) this else copy(line = "Next " + dayName(maxOf(today, next), today))
    if (label == null) return dated
    return dated.copy(flag = if (flag == RoutineFlag.LATE) RoutineFlag.DUE else flag, label = label, aside = "")
}

/** The same status with a rule script's answer to "is it due". */
fun RoutineStatus.withDue(due: Boolean): RoutineStatus = when (this) {
    is RoutineStatus.Window -> copy(due = due)
    is RoutineStatus.SinceLast -> copy(due = due)
}

private fun dayName(day: LocalDate, today: LocalDate): String = when (ChronoUnit.DAYS.between(today, day)) {
    0L -> "today"
    1L -> "tomorrow"
    in 2L..6L -> day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)
    else -> "${day.dayOfMonth} ${day.month.getDisplayName(TextStyle.SHORT, Locale.US)}"
}
