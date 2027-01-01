package com.lifeops.briefing.data

import com.lifeops.briefing.Assignment
import com.lifeops.briefing.RawTaskItem
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.toSync
import com.lifeops.briefing.scheduling.syncFits
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.scheduling.howShort
import com.lifeops.briefing.scheduling.WorkHours
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

const val FLOWSAVVY_SOURCE = com.lifeops.briefing.tasks.FLOWSAVVY_SOURCE

/** [supersededRemoteIds] of the tasks kept on this phone. */
fun supersededRemoteIds(owned: List<OwnedTaskEntity>): Set<String> =
    com.lifeops.briefing.tasks.supersededRemoteIds(owned.map { it.toSync() })

/** [remote] tasks plus the open ones on this phone, each counted once. */
fun withOwnedTasks(remote: List<RawTaskItem>, owned: List<OwnedTaskEntity>, zone: ZoneId = ZoneId.systemDefault()): List<RawTaskItem> {
    val superseded = supersededRemoteIds(owned)
    val waiting = ownedWaiting(owned)
    return remote.filterNot { it.id in superseded } + owned.filter { it.remainingDurationMillis > 0 }.map {
        RawTaskItem(
            id = it.id, title = it.title,
            dueDateTime = it.deadlineEpochMillis?.let { due -> LocalDateTime.ofInstant(Instant.ofEpochMilli(due), zone).toString() },
            durationMinutes = (it.estimatedDurationMillis / 60_000).toInt(),
            progressMinutes = ((it.estimatedDurationMillis - it.remainingDurationMillis) / 60_000).toInt(),
            earliestDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(it.earliestStartEpochMillis), zone).toString(),
            priority = it.priority,
            hours = it.hoursSpec,
            list = it.tags.firstOrNull(),
            bufferMinutes = it.bufferBeforeMinutes + it.bufferAfterMinutes,
            after = waiting[it.id].orEmpty(),
        )
    }
}

/** A task that is short of time: its title, and the title with how late it would be. */
data class ShortTask(val title: String, val reason: String)

/**
 * Upcoming work that cannot be finished in time with [hours], by the same verdicts
 * as the task list ([syncFits]). [owned] are the phone's tasks, as the list has
 * them; [assignments] add those kept elsewhere. Overdue work is reported
 * separately.
 */
fun shortOfTime(
    assignments: List<Assignment>, now: LocalDateTime, hours: WorkHours, zone: ZoneId = ZoneId.systemDefault(),
    busy: List<TimeSpan> = emptyList(), owned: List<OwnedTaskEntity> = emptyList(),
): List<ShortTask> {
    val start = now.atZone(zone).toInstant()
    fun after(hoursFromNow: Double) = start.plusSeconds((hoursFromNow * 3600).toLong()).toEpochMilli()
    val here = owned.mapTo(mutableSetOf()) { it.id }
    val elsewhere = assignments.withIndex().filter { (_, it) -> it.id !in here && (it.remainingMin ?: 0.0) > 0 }
        .map { (index, it) ->
            val minutes = it.remainingMin!!.toLong()
            SyncTask(
                it.id ?: "#$index", it.title ?: "", minutes * 60_000,
                earliestStartEpochMillis = it.startsInHours?.let(::after) ?: start.toEpochMilli(),
                deadlineEpochMillis = it.dueInHours?.let(::after), priority = it.priority, hoursSpec = it.hours,
                tags = listOfNotNull(it.list), bufferBeforeMinutes = it.bufferMinutes,
            )
        }
    val tasks = owned.map { it.toSync() } + elsewhere
    val verdicts = syncFits(tasks, hours, start, zone, busy)
    // Only work with a due time of its own is named; what it waits on has none to miss.
    return tasks.filter { it.deadlineEpochMillis != null && verdicts[it.id]?.let { fit -> fit.short && !fit.overdue } == true }
        .sortedBy { it.deadlineEpochMillis }
        .map { ShortTask(it.title, "${it.title}, ${verdicts.getValue(it.id).howShort().replaceFirstChar(Char::lowercase)}") }
}
