package com.lifeops.briefing.calendar

import com.lifeops.briefing.data.dueAt
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.sync.SyncTask
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

enum class CalView(val label: String, val days: Int) {
    DAY("Day", 1), THREE_DAYS("3 days", 3), FOUR_DAYS("4 days", 4), SEVEN_DAYS("7 days", 7), WEEK("Week", 7),
}

/** The days shown with [anchor] in view; a week starts on [weekStart], the others on [anchor]. */
fun shownDays(view: CalView, anchor: LocalDate, weekStart: DayOfWeek = DayOfWeek.SUNDAY): List<LocalDate> {
    val first = if (view == CalView.WEEK) anchor.with(TemporalAdjusters.previousOrSame(weekStart)) else anchor
    return (0L until view.days).map { first.plusDays(it) }
}

/**
 * One press of an arrow: a day, or a week in week view. With [far] (shift) it
 * is a week, but four days in the 4-day view.
 */
fun moveAnchor(view: CalView, anchor: LocalDate, forward: Boolean, far: Boolean = false): LocalDate {
    val step = when {
        view == CalView.WEEK -> 7L
        far -> if (view == CalView.FOUR_DAYS) 4L else 7L
        else -> 1L
    }
    return anchor.plusDays(if (forward) step else -step)
}

/** Dragging lands on this many minutes. */
const val SNAP_MINUTES = 15

fun snap(minutes: Int, step: Int = SNAP_MINUTES): Int = Math.floorDiv(minutes + step / 2, step) * step

private fun at(date: LocalDate, minute: Int, zone: ZoneId): Instant =
    date.atStartOfDay().plusMinutes(minute.toLong()).atZone(zone).toInstant()

/**
 * [span] dragged [days] columns and [minutes] down: it keeps its length, starts
 * on a quarter hour of the wall clock, and starts within the day it lands on.
 */
fun moved(span: TimeSpan, days: Int, minutes: Int, zone: ZoneId): TimeSpan {
    val local = LocalDateTime.ofInstant(span.start, zone)
    val start = snap(local.toLocalTime().toSecondOfDay() / 60 + minutes).coerceIn(0, DAY_MINUTES - SNAP_MINUTES)
    val from = at(local.toLocalDate().plusDays(days.toLong()), start, zone)
    return TimeSpan(from, from + span.duration)
}

/** [span] with its end dragged by [minutes]: on a quarter hour, at least one long, at most a day. */
fun resized(span: TimeSpan, minutes: Int, zone: ZoneId): TimeSpan {
    val local = LocalDateTime.ofInstant(span.end, zone)
    val end = snap(local.toLocalTime().toSecondOfDay() / 60 + minutes)
    val to = at(local.toLocalDate(), end, zone)
    val least = span.start + Duration.ofMinutes(SNAP_MINUTES.toLong())
    return TimeSpan(span.start, to.coerceIn(least, span.start + Duration.ofDays(1)))
}

/** A new item dragged out on empty grid from one minute of [date] to another; a tap gives an hour. */
fun drawn(date: LocalDate, from: Int, to: Int, zone: ZoneId): TimeSpan {
    val step = SNAP_MINUTES
    val a = Math.floorDiv(minOf(from, to), step) * step
    val b = Math.floorDiv(maxOf(from, to) + step - 1, step) * step
    val start = a.coerceIn(0, DAY_MINUTES - step)
    val end = if (from == to) start + 60 else maxOf(b, start + step)
    return TimeSpan(at(date, start, zone), at(date, end, zone))
}

/** What can be done with a task block that was dragged or resized. */
enum class Choice { MOVE, POSTPONE_TIME, POSTPONE_DATE, BY_DATE, DURATION, LOCK }

data class Option(val choice: Choice, val label: String)

private val DAY_LABEL = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)
private val TIME_LABEL = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

/**
 * The choices for [item] dropped at [to]. A locked block just moves. One the
 * planner placed can stay automatic when the drop says something clear: later
 * that day, a later day, or an earlier day; otherwise it can only be locked.
 */
fun dropOptions(item: CalItem, to: TimeSpan, now: Instant, zone: ZoneId): List<Option> {
    if (item.task == null || item.preview || to == item.span) return emptyList()
    if (item.pinned) return listOf(Option(Choice.MOVE, "Move"))
    val lock = Option(Choice.LOCK, "Lock here")
    val before = item.span.start.atZone(zone)
    val after = to.start.atZone(zone)
    if (to.start == item.span.start) {
        return listOf(Option(Choice.DURATION, "Change duration"), lock)
    }
    if (to.start < now) return listOf(lock)
    val day = after.toLocalDate()
    val auto = when {
        day > before.toLocalDate() -> Option(Choice.POSTPONE_DATE, "Postpone to ${DAY_LABEL.format(day)}")
        day < before.toLocalDate() -> Option(Choice.BY_DATE, "Schedule by ${DAY_LABEL.format(day)}")
        to.start > item.span.start -> Option(Choice.POSTPONE_TIME, "Postpone to ${TIME_LABEL.format(after)}")
        else -> null
    }
    return listOfNotNull(auto, lock)
}

private fun SyncTask.withEstimate(change: Duration): SyncTask {
    val least = spentDurationMillis + Duration.ofMinutes(SNAP_MINUTES.toLong()).toMillis()
    val next = maxOf(least, estimatedDurationMillis + change.toMillis())
    return if (next == estimatedDurationMillis) this else copy(estimatedDurationMillis = next, estimateGuessed = false)
}

/** [item]'s task after [choice] for a drop at [to]. */
fun dropped(task: SyncTask, item: CalItem, to: TimeSpan, choice: Choice, zone: ZoneId): SyncTask {
    val grown = to.duration - item.span.duration
    return when (choice) {
        Choice.MOVE, Choice.LOCK -> {
            val others = if (item.pinned) task.pinned - item.span else task.pinned
            task.withEstimate(grown).copy(pinnedBlocksJson = encodePins(others + to))
        }
        Choice.DURATION -> task.withEstimate(grown)
        Choice.POSTPONE_TIME -> task.copy(earliestStartEpochMillis = to.start.toEpochMilli()).withEstimate(grown)
        Choice.POSTPONE_DATE -> task.copy(
            earliestStartEpochMillis = to.start.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli(),
        )
        Choice.BY_DATE -> {
            val end = to.start.atZone(zone).toLocalDate().atTime(LocalTime.of(23, 59)).atZone(zone).toInstant()
                .toEpochMilli()
            task.dueAt(minOf(task.deadlineEpochMillis ?: end, end), zone).copy(
                // It cannot be both due by then and not startable until later.
                earliestStartEpochMillis = minOf(task.earliestStartEpochMillis, item.span.start.toEpochMilli(), to.start.toEpochMilli()),
            )
        }
    }
}

/** Auto-schedule off: every block the planner gave this task on [at]'s day is kept where it is. */
fun locked(task: SyncTask, span: TimeSpan): SyncTask =
    task.copy(pinnedBlocksJson = encodePins(task.pinned.filterNot { it.overlaps(span) } + span))

/** Auto-schedule on again. */
fun unlocked(task: SyncTask): SyncTask = task.copy(pinnedBlocksJson = "[]")

/**
 * Before ticking a task off from [span] of the calendar: the time stays there,
 * so the finished task is still shown when it was done.
 */
fun keptWhereDone(task: SyncTask, span: TimeSpan): SyncTask =
    if (task.pinned.isNotEmpty()) task else task.copy(pinnedBlocksJson = encodePins(listOf(span), done = true))

/** What the calendar leaves out: tags by name ("" for untagged), calendars by id, finished tasks. */
data class CalFilter(
    val tags: Set<String> = emptySet(),
    val calendars: Set<Long> = emptySet(),
    val showDone: Boolean = true,
)

/** Hiding changes only what is drawn: hidden things still take their time. */
fun visible(items: List<CalItem>, filter: CalFilter): List<CalItem> = items.filter { item ->
    val task = item.task
    val event = item.event
    when {
        task != null -> task.tags.ifEmpty { listOf("") }.none { it in filter.tags } && (filter.showDone || !item.done)
        event != null -> event.calendarId !in filter.calendars && event.tags.none { it in filter.tags }
        else -> true
    }
}
