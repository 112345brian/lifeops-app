package com.lifeops.briefing.ui

import com.lifeops.briefing.availability.isAvailable
import com.lifeops.briefing.pins.chainOf
import com.lifeops.briefing.scheduling.Prefer
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.DefaultPartRules
import com.lifeops.briefing.tasks.linkIds
import com.lifeops.briefing.views.PartTaskViews
import com.lifeops.briefing.views.SavedView
import com.lifeops.briefing.views.Status
import com.lifeops.briefing.views.TaskFilter
import java.time.Instant
import java.time.ZoneId

/* What the goal screen, a pinned task and the parts widget show. All of it comes from the
 * shared rules and views; nothing is fetched. */

/** A task and everything it waits for, as listed: [ready] can be worked on now, [blocked]
 * is held by something or has not opened, [done] is finished. */
internal data class Goal(
    val task: SyncTask,
    val ready: List<SyncTask>,
    val blocked: List<SyncTask>,
    val done: List<SyncTask>,
    /** The work still to do, the goal's own included. */
    val leftMillis: Long,
) {
    val steps: Int get() = ready.size + blocked.size + done.size
}

/** Null when there is no such task. */
internal fun goalOf(id: String, tasks: List<SyncTask>, now: Long): Goal? {
    val chain = chainOf(id, tasks)
    val task = chain.firstOrNull() ?: return null
    val (done, open) = chain.drop(1).partition { it.completed }
    val (ready, blocked) = open.partition { canFinish(it.id, tasks, now) }
    val left = if (task.completed) 0L
    else chain.filter { !it.completed && !it.noOwnWork }.sumOf { it.remainingDurationMillis }
    return Goal(task, ready, blocked, done, left)
}

/** The open tasks that wait for others, by name. */
internal fun wholesWithParts(tasks: List<SyncTask>): List<SyncTask> = tasks
    .filter { !it.completed && it.linkIds.isNotEmpty() && DefaultPartRules.parts(it.id, tasks).isNotEmpty() }
    .sortedWith(compareBy<SyncTask, String>(String.CASE_INSENSITIVE_ORDER) { it.title }.thenBy { it.id })

/** The parts of [whole] that can be worked on now, in the order tasks are listed. */
internal fun nextActions(
    whole: String, tasks: List<SyncTask>, prefer: Prefer, now: Instant, zone: ZoneId,
): List<SyncTask> {
    val view = SavedView("parts:next", "Next", TaskFilter(partOf = whole, statuses = setOf(Status.READY, Status.DOING)))
    return PartTaskViews(DefaultPartRules, prefer).apply(view, tasks, now, zone).flatMap { it.tasks }
        .filter { isAvailable(it.earliestStartEpochMillis, now.toEpochMilli()) }
}

/** Whether [id] may be finished from a list: it is open, its start time has come and nothing
 * blocks it, be that a task, a part, its turn or something outside the list. */
internal fun canFinish(id: String, tasks: List<SyncTask>, now: Long): Boolean {
    val task = tasks.find { it.id == id } ?: return false
    return !task.completed && isAvailable(task.earliestStartEpochMillis, now) &&
        DefaultPartRules.blockers(id, tasks).isEmpty()
}
