package com.lifeops.briefing.scheduling

import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NotableEvent
import com.lifeops.briefing.data.RemoteDue
import com.lifeops.briefing.data.TodayEvent
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.supersededRemoteIds
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/*
 * Which upcoming things a widget shows when it cannot show them all. Every widget and
 * preview picks through here: one task and one event before more of either, the more
 * important first, then the sooner.
 */

/** Priority 1 or more marks a task or event important. */
private const val IMPORTANT = 1

/** An important task due further off than this counts as a normal one. */
private val IMPORTANT_LOOKAHEAD = Duration.ofDays(14)
private val URGENT = Duration.ofHours(24)

private const val RANK_LOW = 0
private const val RANK_NORMAL = 10
private const val RANK_HIGH = 30
private const val RANK_DUE_SOON = 40
private const val RANK_ASAP = 50
private const val RANK_OVERDUE = 60

/** [priority] is the task's -1 to 2, which an event gets from its tags. */
fun eventRank(priority: Int): Int = when {
    priority >= PRIORITY_ASAP -> RANK_ASAP
    priority >= IMPORTANT -> RANK_HIGH
    priority <= PRIORITY_LOW -> RANK_LOW
    else -> RANK_NORMAL
}

fun taskRank(task: NextTask, now: Long): Int {
    val due = task.deadline
    return when {
        due != null && due <= now -> RANK_OVERDUE
        task.priority >= IMPORTANT && due != null && due > now + IMPORTANT_LOOKAHEAD.toMillis() -> RANK_NORMAL
        task.priority >= PRIORITY_ASAP -> RANK_ASAP
        due != null && due <= now + URGENT.toMillis() -> RANK_DUE_SOON
        else -> eventRank(task.priority)
    }
}

/** Most important first; equals keep the order the app planned them in. */
fun rankedTasks(tasks: List<NextTask>, now: Long): List<NextTask> = tasks.sortedByDescending { taskRank(it, now) }

/** The [count] highest ranked, left in the order they came in. */
fun <T> topKeepingOrder(items: List<T>, count: Int, rank: (T) -> Int): List<T> {
    if (count >= items.size) return items
    val chosen = items.indices.sortedByDescending { rank(items[it]) }.take(count.coerceAtLeast(0)).toSet()
    return items.filterIndexed { index, _ -> index in chosen }
}

/** [today] less those [known] (which has their ends) shows to be over. */
fun stillOn(today: List<TodayEvent>, known: List<CalendarEvent>, now: Instant, zone: ZoneId): List<TodayEvent> {
    if (today.isEmpty() || known.isEmpty()) return today
    fun key(title: String, start: LocalDateTime) = title.trim().lowercase() to start.withSecond(0).withNano(0)
    val (over, on) = known.filterNot { it.allDay }.partition { it.span.end <= now }
    fun keys(events: List<CalendarEvent>) =
        events.mapTo(HashSet()) { key(it.title, it.span.start.atZone(zone).toLocalDateTime()) }
    val gone = keys(over) - keys(on)
    return today.filterNot { event ->
        val start = event.start?.let { runCatching { LocalDateTime.parse(it.take(19)) }.getOrNull() }
        start != null && key(event.title, start) in gone
    }
}

/** What is left of today and what comes after it, as one list, soonest first. */
fun upcomingEvents(today: List<TodayEvent>, coming: List<NotableEvent>, date: LocalDate): List<NotableEvent> {
    val weekday = date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.US)
    val mine = today.map { NotableEvent(it.title, date.toString(), weekday, it.start, it.priority) }
    return (mine + coming).distinctBy { it.title.trim().lowercase() to it.start?.take(16).orEmpty() + it.date }
}

sealed interface UpcomingRow {
    data class Due(val task: NextTask) : UpcomingRow
    data class Happening(val event: NotableEvent) : UpcomingRow
}

/**
 * The [rows] things to show, in the order to show them. With two or more rows there is
 * one task and one event before a second of either; the rest go by rank. A single row
 * goes to the higher rank, and to the event on a tie, which cannot be caught up later.
 * A task in [keep] (just ticked, still offering Undo) keeps its place.
 */
fun pickUpcoming(
    tasks: List<NextTask>, events: List<NotableEvent>, rows: Int, now: Long, keep: Set<String> = emptySet(),
): List<UpcomingRow> {
    if (rows <= 0) return emptyList()
    fun rank(row: UpcomingRow) = when (row) {
        is UpcomingRow.Due -> if (row.task.id in keep) Int.MAX_VALUE else taskRank(row.task, now)
        is UpcomingRow.Happening -> eventRank(row.event.priority)
    }
    // Stable sorts: equal events stay soonest first, equal tasks as planned.
    val due = tasks.map { UpcomingRow.Due(it) }.sortedByDescending(::rank)
    val happening = events.map { UpcomingRow.Happening(it) }.sortedByDescending(::rank)
    // Events lead each list, so a stable sort gives them the tie.
    val first = listOfNotNull(happening.firstOrNull(), due.firstOrNull()).sortedByDescending(::rank)
    // Beyond the first of each, equals take turns.
    val events2 = happening.drop(1)
    val tasks2 = due.drop(1)
    val rest = (0 until maxOf(events2.size, tasks2.size))
        .flatMap { listOfNotNull(events2.getOrNull(it), tasks2.getOrNull(it)) }
        .sortedByDescending(::rank)
    return (first + rest).take(rows)
}

/** Open tasks past their deadline, and those close to it; each is counted once. */
data class DueBadges(val overdue: Int = 0, val near: Int = 0) {
    val none: Boolean get() = overdue == 0 && near == 0
}

/**
 * Counts every open task by the Today sign's terms: overdue is a passed deadline; close is
 * short of time or tight by [verdicts] (what the deadline reminders warn of), or due today.
 * [remote] are FlowSavvy's own, less those this phone has a copy of.
 */
fun dueBadges(
    tasks: List<SyncTask>, verdicts: Map<String, Fit>, remote: List<RemoteDue>, now: Instant, zone: ZoneId,
): DueBadges {
    val millis = now.toEpochMilli()
    val today = now.atZone(zone).toLocalDate()
    // A deadline at midnight belongs to the day it ends.
    fun dueToday(deadline: Long) = Instant.ofEpochMilli(deadline - 1).atZone(zone).toLocalDate() == today
    var overdue = 0
    var near = 0
    for (task in tasks) {
        if (task.completed || task.remainingDurationMillis <= 0) continue
        val deadline = task.deadlineEpochMillis
        val fit = verdicts[task.id]?.takeUnless { it.released }
        when {
            deadline != null && deadline <= millis -> overdue++
            fit?.short == true || fit?.tight == true || deadline != null && dueToday(deadline) -> near++
        }
    }
    val copied = supersededRemoteIds(tasks)
    for (task in remote) {
        if (task.id in copied) continue
        when {
            task.deadline <= millis -> overdue++
            task.atRisk || dueToday(task.deadline) -> near++
        }
    }
    return DueBadges(overdue, near)
}
