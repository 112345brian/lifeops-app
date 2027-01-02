package com.lifeops.desktop

import com.lifeops.briefing.tasks.taskTree
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.calendar.pinned
import com.lifeops.briefing.calendar.planDays
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/* What the goal page and the timeline's move question work out. All of it is pure. */

/**
 * Open tasks due after something that waits for them, directly or through others: task id to the
 * id of the earliest due of those. Loops end.
 */
internal fun dueAfterWaiting(tasks: List<SyncTask>): Map<String, String> {
    val open = tasks.filter { !it.completed }.associateBy { it.id }
    val found = HashMap<String, SyncTask>()
    open.values.filter { it.deadlineEpochMillis != null }
        .sortedWith(compareBy<SyncTask> { it.deadlineEpochMillis }.thenBy { it.id })
        .forEach { waiting ->
            val seen = hashSetOf(waiting.id)
            val next = ArrayDeque(taskTree(tasks).links(waiting.id))
            while (next.isNotEmpty()) {
                val before = open[next.removeFirst()] ?: continue
                if (!seen.add(before.id)) continue
                if (before.deadlineEpochMillis.let { it != null && it > waiting.deadlineEpochMillis!! }) {
                    found.putIfAbsent(before.id, waiting)
                }
                next.addAll(taskTree(tasks).links(before.id))
            }
        }
    return found.mapValues { it.value.id }
}

/** One line for each date [edits] would change: "Essay: due Jan 6 to Jan 8". */
internal fun shiftWords(
    tasks: List<SyncTask>, edits: Map<String, (SyncTask) -> SyncTask>, zone: ZoneId, today: LocalDate,
): List<String> = tasks.mapNotNull { was ->
    val then = edits[was.id]?.invoke(was) ?: return@mapNotNull null
    val from = was.deadlineEpochMillis
    val to = then.deadlineEpochMillis
    val (word, before, after) = if (from != to && from != null && to != null) {
        Triple("due", dueDay(from, zone), dueDay(to, zone))
    } else if (was.earliestStartEpochMillis != then.earliestStartEpochMillis) {
        fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
        Triple("start", day(was.earliestStartEpochMillis), day(then.earliestStartEpochMillis))
    } else {
        return@mapNotNull null
    }
    "${was.title}: $word ${dayLabel(before, today)} to ${dayLabel(after, today)}"
}

/** Lines for what [edits] would newly leave due after what waits for it. */
internal fun becomingDueAfter(tasks: List<SyncTask>, edits: Map<String, (SyncTask) -> SyncTask>): List<String> {
    val before = dueAfterWaiting(tasks)
    val titles = tasks.associate { it.id to it.title }
    return dueAfterWaiting(applied(tasks, edits)).filter { before[it.key] != it.value }
        .map { "${titles[it.key]} would be due after ${titles[it.value]}" }.sorted()
}

private const val PLAN_AT_LEAST = 30L
private const val PLAN_AT_MOST = 120L
private const val PLAN_PAST = 14L

/**
 * The open tasks that set when [goalId] is finished: the goal, then of what it waits for the one
 * the planner finishes last, and so on down. One the planner finds no time for is later than any
 * it places. Empty when nothing open is waited for.
 */
internal fun finishPath(
    goalId: String, tasks: List<SyncTask>, hours: WorkHours, now: Instant, zone: ZoneId, busy: List<TimeSpan> = emptyList(),
): List<String> {
    val open = tasks.filter { !it.completed }.associateBy { it.id }
    val goal = open[goalId] ?: return emptyList()
    val tree = taskTree(tasks)
    if (tree.links(goalId).none { it in open }) return emptyList()
    val today = now.atZone(zone).toLocalDate()
    val due = goal.deadlineEpochMillis?.let { ChronoUnit.DAYS.between(today, dueDay(it, zone)) } ?: 0L
    val through = today.plusDays((due + PLAN_PAST).coerceIn(PLAN_AT_LEAST, PLAN_AT_MOST))
    val plan = planDays(tasks, busy, hours, now, through, zone)
    // Null for a task with no work of its own: it ends when what it waits for does.
    fun end(task: SyncTask): Instant? {
        if (task.noOwnWork) return null
        if ((plan.left[task.id] ?: Duration.ZERO) > Duration.ZERO) return Instant.MAX
        return (listOfNotNull(plan.finished[task.id]) + task.pinned.map { it.end }).maxOrNull() ?: Instant.MAX
    }
    // The latest end at or under a task, then the most work still to be done in a row.
    val found = HashMap<String, Pair<Instant, Long>>()
    fun weight(id: String, above: Set<String>): Pair<Instant, Long> {
        found[id]?.let { return it }
        val task = open.getValue(id)
        val under = tree.links(id).filter { it in open && it !in above && it != id }.map { weight(it, above + id) }
        val ends = listOfNotNull(end(task)) + under.map { it.first }
        val result = (ends.maxOrNull() ?: Instant.MIN) to
            task.remainingDurationMillis + (under.maxOfOrNull { it.second } ?: 0L)
        found[id] = result
        return result
    }
    val path = linkedSetOf(goalId)
    var at = goal
    while (true) {
        val next = tree.links(at.id).filter { it in open && it !in path }
            .map { it to weight(it, path.toSet()) }
            .sortedWith(compareByDescending<Pair<String, Pair<Instant, Long>>> { it.second.first }
                .thenByDescending { it.second.second }.thenBy { it.first })
            .firstOrNull()?.first ?: break
        path += next
        at = open.getValue(next)
    }
    return path.toList()
}
