package com.lifeops.desktop

import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.data.reanchored
import com.lifeops.briefing.data.withLead
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.syncFits
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.partIds
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/* What the Timeline page works out. All of it is pure. */

/** What a drag takes hold of: the whole bar, its start or its due end. */
internal enum class TimelineDrag { MOVE, START, DUE }

/** One task's bar, [first] to [last] inclusive. */
internal data class TimelineRow(
    val task: SyncTask,
    val first: LocalDate,
    val last: LocalDate,
    val hasStart: Boolean,
    val hasDue: Boolean,
    /** Days the planner has work for it. */
    val planned: Set<LocalDate>,
)

private fun dayOf(millis: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

/** A deadline at midnight belongs to the day before. */
internal fun dueDay(millis: Long, zone: ZoneId): LocalDate = dayOf(millis - 1, zone)

/** Open tasks that are due or have planned time, earliest first. */
internal fun timelineRows(
    tasks: List<SyncTask>, planned: List<Pair<String, TimeSpan>>, zone: ZoneId,
): List<TimelineRow> {
    val days = HashMap<String, MutableSet<LocalDate>>()
    planned.forEach { (id, span) -> days.getOrPut(id) { mutableSetOf() } += dayOf(span.start.toEpochMilli(), zone) }
    return tasks.filter { !it.completed }.mapNotNull { task ->
        val mine: Set<LocalDate> = days[task.id].orEmpty()
        val start = task.earliestStartEpochMillis.takeIf { it > 0 }?.let { dayOf(it, zone) }
        val due = task.deadlineEpochMillis?.let { dueDay(it, zone) }
        if (due == null && mine.isEmpty()) return@mapNotNull null
        val ends = listOfNotNull(start, due) + if (due == null) mine else emptySet()
        TimelineRow(task, ends.minOrNull()!!, ends.maxOrNull()!!, start != null, due != null, mine)
    }.sortedWith(compareBy<TimelineRow> { it.first }.thenBy { it.last }.thenBy { it.task.title }.thenBy { it.task.id })
}

internal val DAY_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy")

/** Past its due day. */
internal fun TimelineRow.late(today: LocalDate): Boolean = hasDue && last < today

/** What a bar says to a screen reader. */
internal fun barWords(row: TimelineRow, today: LocalDate, zone: ZoneId): String = listOfNotNull(
    row.task.title,
    row.task.earliestStartEpochMillis.takeIf { it > 0 }?.let { "start ${dayOf(it, zone).format(DAY_FORMAT)}" },
    row.task.deadlineEpochMillis?.let { "due ${dueDay(it, zone).format(DAY_FORMAT)}" }
        ?: "planned ${row.first.format(DAY_FORMAT)} to ${row.last.format(DAY_FORMAT)}",
    "late".takeIf { row.late(today) },
).joinToString(", ")

/** What [task] cannot finish before: what it waits for and its parts, each once. */
internal fun beforeIds(task: SyncTask): List<String> =
    (dependencyIds(task.dependenciesJson) + task.partIds).filter { it != task.id }.distinct()

private fun shifted(millis: Long, days: Long, zone: ZoneId): Long =
    Instant.ofEpochMilli(millis).atZone(zone).plusDays(days).toInstant().toEpochMilli()

/**
 * [task] after a drag of [days]. Only its start and due time change, and what a repeat keeps of
 * them. An end never crosses the other one.
 */
internal fun dragged(task: SyncTask, drag: TimelineDrag, days: Long, zone: ZoneId): SyncTask {
    if (days == 0L) return task
    val from = task.earliestStartEpochMillis
    val due = task.deadlineEpochMillis
    var start = from
    var end = due
    if (drag != TimelineDrag.DUE && from > 0) {
        start = shifted(from, days, zone)
        if (drag == TimelineDrag.START && due != null) start = minOf(start, maxOf(due, from))
    }
    if (drag != TimelineDrag.START && due != null) {
        end = shifted(due, days, zone)
        if (drag == TimelineDrag.DUE && from > 0) end = maxOf(end, minOf(from, due))
    }
    if (start == from && end == due) return task
    var rule = reanchored(task.recurrenceJson, due, end, zone)
    // A new start is a new lead time for the repeats after this one.
    if (drag == TimelineDrag.START) rule = withLead(rule, start, end, zone)
    return task.copy(earliestStartEpochMillis = start, deadlineEpochMillis = end, recurrenceJson = rule)
}

/** The open tasks that wait for [id], directly or through others. */
internal fun dependentsOf(id: String, tasks: List<SyncTask>): List<SyncTask> {
    val open = tasks.filter { !it.completed }
    val waits = open.associate { it.id to beforeIds(it) }
    val found = linkedSetOf(id)
    do {
        val more = waits.filter { (other, before) -> other !in found && before.any { it in found } }.keys
        found.addAll(more)
    } while (more.isNotEmpty())
    return open.filter { it.id != id && it.id in found }
}

/** What one drag changes: task id to how far and what of it. */
internal data class TimelineMove(val id: String, val drag: TimelineDrag)

/** The edits of a drag of [days] on [id], its dependents moved whole with it when [withDependents]. */
internal fun timelineEdits(
    id: String, drag: TimelineDrag, days: Long, tasks: List<SyncTask>, withDependents: Boolean, zone: ZoneId,
): Map<String, (SyncTask) -> SyncTask> {
    val task = tasks.find { it.id == id && !it.completed } ?: return emptyMap()
    val moves = listOf(TimelineMove(id, drag)) +
        // A start moved alone leaves the end where it was, so nothing after it has to move.
        if (withDependents && drag != TimelineDrag.START) {
            dependentsOf(task.id, tasks).map { TimelineMove(it.id, TimelineDrag.MOVE) }
        } else {
            emptyList()
        }
    val byId = tasks.associateBy { it.id }
    return moves.filter { move -> byId.getValue(move.id).let { dragged(it, move.drag, days, zone) != it } }
        .associate { move -> move.id to { it: SyncTask -> dragged(it, move.drag, days, zone) } }
}

internal fun applied(tasks: List<SyncTask>, edits: Map<String, (SyncTask) -> SyncTask>): List<SyncTask> =
    tasks.map { edits[it.id]?.invoke(it) ?: it }

/** Titles of the tasks that fit now and would not after [edits]. */
internal fun becomingShort(
    tasks: List<SyncTask>, edits: Map<String, (SyncTask) -> SyncTask>, hours: WorkHours, now: Instant, zone: ZoneId,
    busy: List<TimeSpan>,
): List<String> {
    if (edits.isEmpty()) return emptyList()
    val before = syncFits(tasks, hours, now, zone, busy)
    val after = applied(tasks, edits)
    val then = syncFits(after, hours, now, zone, busy)
    return after.filter { then[it.id]?.short == true && before[it.id]?.short != true }.map { it.title }
}

/** A drag that was made, to take back. */
internal data class TimelineStep(val before: List<SyncTask>, val after: List<SyncTask>)

internal fun timelineStep(tasks: List<SyncTask>, edits: Map<String, (SyncTask) -> SyncTask>): TimelineStep {
    val before = tasks.filter { it.id in edits }
    return TimelineStep(before, applied(before, edits))
}

/** Puts the dates back where they still are as the drag left them. Later changes stay. */
internal fun undoEdits(step: TimelineStep): Map<String, (SyncTask) -> SyncTask> {
    val after = step.after.associateBy { it.id }
    return step.before.associate { was ->
        val left = after.getValue(was.id)
        was.id to { now: SyncTask ->
            if (now.earliestStartEpochMillis != left.earliestStartEpochMillis ||
                now.deadlineEpochMillis != left.deadlineEpochMillis
            ) {
                now
            } else {
                now.copy(
                    earliestStartEpochMillis = was.earliestStartEpochMillis,
                    deadlineEpochMillis = was.deadlineEpochMillis,
                    recurrenceJson = if (now.recurrenceJson == left.recurrenceJson) was.recurrenceJson else now.recurrenceJson,
                )
            }
        }
    }
}

/** Planned work on each day from [from], [days] of them. */
internal fun plannedPerDay(
    planned: List<Pair<String, TimeSpan>>, from: LocalDate, days: Int, zone: ZoneId,
): List<Duration> {
    val sums = MutableList(days) { Duration.ZERO }
    planned.forEach { (_, span) ->
        val at = ChronoUnit.DAYS.between(from, dayOf(span.start.toEpochMilli(), zone))
        if (at >= 0 && at < days) sums[at.toInt()] = sums[at.toInt()] + span.duration
    }
    return sums
}
