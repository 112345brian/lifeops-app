package com.lifeops.briefing.tasks

import com.lifeops.briefing.availability.isAvailable
import com.lifeops.briefing.availability.waitingOn
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.syncFits
import com.lifeops.briefing.scheduling.arranged
import com.lifeops.briefing.scheduling.inTaskOrder
import com.lifeops.briefing.scheduling.listGroup
import com.lifeops.briefing.sync.SyncTask
import java.time.Instant
import java.time.ZoneId

/* How tasks kept in LifeOps and FlowSavvy's own list make one list, on every device. */

const val FLOWSAVVY_SOURCE = "flowsavvy"

/** The FlowSavvy id a task's own id came from, or null. */
fun flowSavvyOrigin(taskId: String): String? = taskId.takeIf { it.startsWith("$FLOWSAVVY_SOURCE:") }
    ?.removePrefix("$FLOWSAVVY_SOURCE:")?.substringBeforeLast('~')

/** FlowSavvy ids that have a copy among [tasks]. The copy wins, open or done.
 * A repeat made from a copy still stands for it once the copy is gone. */
fun supersededRemoteIds(tasks: List<SyncTask>): Set<String> = tasks.mapNotNull {
    if (it.sourceProvider == FLOWSAVVY_SOURCE) it.sourceId else flowSavvyOrigin(it.id)
}.toSet()

/**
 * [next] (FlowSavvy's list) plus the outstanding [tasks], overdue first, then short of
 * time with [hours], then by priority. A task copied from FlowSavvy is listed once, as
 * the copy, so it is edited and finished here; a finished copy hides the original.
 * Work not yet available or waiting is left out.
 */
fun todayTasks(
    next: NextTasksState, tasks: List<SyncTask>, hours: WorkHours, now: Instant,
    zone: ZoneId = ZoneId.systemDefault(), busy: List<TimeSpan> = emptyList(),
): NextTasksState {
    val superseded = supersededRemoteIds(tasks)
    val open = tasks.filter { it.remainingDurationMillis > 0 }
    val copies = open.filter { it.sourceProvider == FLOWSAVVY_SOURCE }.associateBy { it.sourceId }
    val waiting = waitingOn(tasks)
    val millis = now.toEpochMilli()
    val remote = next.tasks.mapNotNull { task ->
        if (task.id !in superseded) task
        else copies[task.id]?.takeIf { it.isAvailable(millis, waiting) }?.let {
            task.copy(id = it.id, title = it.title, priority = it.priority, deadline = it.deadlineEpochMillis)
        }
    }
    val shown = remote.mapTo(mutableSetOf()) { it.id }
    val local = inTaskOrder(tasks, hours.sets.prefer)
        .filter { it.remainingDurationMillis > 0 && it.id !in shown && it.isAvailable(millis, waiting) }
        .map { NextTask(it.id, it.title, start = null, priority = it.priority, deadline = it.deadlineEpochMillis) }
    // One moved by hand keeps its place among FlowSavvy's too.
    val own = open.associateBy { it.id }
    val merged = arranged(
        remote + local, { it.id.orEmpty() }, { false },
        { own[it.id]?.let { task -> listGroup(task.priority) } ?: Int.MIN_VALUE }, { own[it.id]?.placedAfter },
    )
    return next.copy(tasks = merged)
}
