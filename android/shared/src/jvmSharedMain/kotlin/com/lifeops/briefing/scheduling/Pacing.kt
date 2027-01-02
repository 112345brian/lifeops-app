package com.lifeops.briefing.scheduling

import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.whenLabel
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/*
 * A long task is spread over the days until shortly before it is due: the planner
 * books a day's share of it (see planDays), and [pace] says where it should stand.
 * The arithmetic takes plain values, so that it also serves a total of several tasks.
 */

/** How much of one task a day realistically takes, however long the day's hours are. */
private val ONE_TASK_A_DAY = Duration.ofHours(2)

/** Less than this is not worth setting a day aside for. */
private val SMALLEST_SHARE = Duration.ofMinutes(30)

/** Shortfalls up to this are noise. */
private val SLACK = Duration.ofMinutes(30)

/** [ONE_TASK_A_DAY], or the [daily] maximum where that is less. */
fun realisticDay(daily: Duration): Duration = daily.takeIf { it > Duration.ZERO && it < ONE_TASK_A_DAY } ?: ONE_TASK_A_DAY

/** More than two realistic days of work. */
fun isLongTask(total: Duration, daily: Duration): Boolean = total > realisticDay(daily).multipliedBy(2)

/**
 * The day to aim to be done by: one to three days before [due], and more than the
 * [bufferDays] that mark a task as soon due, but never over half the time there is.
 */
fun paceTarget(start: LocalDate, due: LocalDate, bufferDays: Int): LocalDate {
    val days = ChronoUnit.DAYS.between(start, due).coerceAtLeast(0)
    val buffer = maxOf((days / 7).coerceIn(1, 3), bufferDays + 1L).coerceAtMost(days / 2)
    return due.minusDays(buffer)
}

private fun quarters(minutes: Long): Duration = Duration.ofMinutes((minutes + 14) / 15 * 15)

/** One day's part of [left] spread over [days], in quarter hours and at least [minBlock]. */
fun dayShare(left: Duration, days: Int, minBlock: Duration): Duration {
    val share = maxOf(quarters((left.toMinutes() + days - 1) / days), SMALLEST_SHARE, minBlock)
    return if (left - share < minBlock) left else share
}

/** Where a long task stands: [byWork] should be done by the end of [by]. */
data class Pace(val by: LocalDate, val byWork: Duration, val behind: Duration)

/**
 * The pace of [total] work from [start] to the [due] day, even over the days that
 * [works] up to [paceTarget]. The checkpoint is a week on. Behind is what should
 * have been done before [today] and is not. Null where there is nothing left, the
 * due day has passed or no day works.
 */
fun pace(
    total: Duration, done: Duration, start: LocalDate, due: LocalDate, today: LocalDate, bufferDays: Int,
    works: (LocalDate) -> Boolean,
): Pace? {
    if (total <= Duration.ZERO || done >= total || today > due) return null
    val target = paceTarget(start, due, bufferDays)
    fun working(until: LocalDate) =
        generateSequence(start) { it.plusDays(1) }.takeWhile { it < until && it <= target }.count(works)
    val all = working(target.plusDays(1))
    if (all == 0) return null
    fun expected(before: LocalDate): Duration =
        if (before > target) total
        else minOf(total, quarters(total.toMinutes() * working(before) / all))
    val by = if (today > target) due else minOf(today.plusDays(6), target)
    val behind = expected(today) - done
    return Pace(
        by, if (today > target) total else expected(by.plusDays(1)),
        if (behind > SLACK) behind else Duration.ZERO,
    )
}

/** The day the task's pace is counted from: when it was made, or may be started if later.
 * Neither moves when the estimate is changed. Null where neither was noted. */
fun paceStart(task: SyncTask, zone: ZoneId): LocalDate? =
    maxOf(task.createdAtEpochMillis ?: 0L, task.earliestStartEpochMillis).takeIf { it > 0 }
        ?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }

/** The day a deadline belongs to; one at midnight belongs to the day it ends. */
fun dueDay(deadlineMillis: Long, zone: ZoneId): LocalDate =
    Instant.ofEpochMilli(deadlineMillis - 1).atZone(zone).toLocalDate()

/** Whether [task] is long enough, and sized by the user, to be paced. */
fun isPaced(task: SyncTask, daily: Duration): Boolean =
    !task.completed && !task.noOwnWork && !task.estimateGuessed && task.deadlineEpochMillis != null &&
        isLongTask(Duration.ofMillis(task.estimatedDurationMillis), daily)

/** [pace] of one task; null for one that is not [isPaced]. */
fun taskPace(task: SyncTask, hours: WorkHours, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Pace? {
    if (!isPaced(task, hours.perDay)) return null
    return pace(
        Duration.ofMillis(task.estimatedDurationMillis), Duration.ofMillis(task.spentDurationMillis),
        paceStart(task, zone) ?: return null, dueDay(task.deadlineEpochMillis!!, zone), today, hours.sets.bufferDays,
    ) { hours.on(it) > Duration.ZERO }
}

/** "12 h by Fri", and how far behind when it is. */
fun paceWords(pace: Pace, today: LocalDate): String {
    val day = whenLabel(pace.by.toString(), today).let { if (it == "Today" || it == "Tomorrow") it.lowercase() else it }
    val behind = if (pace.behind > Duration.ZERO) " \u00b7 ${pace.behind.words()} behind" else ""
    return "${pace.byWork.words()} by $day$behind"
}
