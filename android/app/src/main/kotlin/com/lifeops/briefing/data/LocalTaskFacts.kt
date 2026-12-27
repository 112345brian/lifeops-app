package com.lifeops.briefing.data

import com.lifeops.briefing.Assignment
import com.lifeops.briefing.RawTaskItem
import com.lifeops.briefing.scheduling.Due
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.fits
import com.lifeops.briefing.scheduling.howShort
import com.lifeops.briefing.scheduling.WorkHours
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

const val FLOWSAVVY_SOURCE = "flowsavvy"

/** FlowSavvy ids that have a copy on this phone. The copy wins, open or done.
 * A repeat made here from a copy still stands for it once the copy is gone. */
fun supersededRemoteIds(owned: List<OwnedTaskEntity>): Set<String> = owned.mapNotNull {
    if (it.sourceProvider == FLOWSAVVY_SOURCE) it.sourceId else flowSavvyOrigin(it.id)
}.toSet()

/** The FlowSavvy id a task's own id came from, or null. */
fun flowSavvyOrigin(taskId: String): String? = taskId.takeIf { it.startsWith("$FLOWSAVVY_SOURCE:") }
    ?.removePrefix("$FLOWSAVVY_SOURCE:")?.substringBeforeLast('~')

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
            list = it.listName,
            bufferMinutes = it.bufferBeforeMinutes + it.bufferAfterMinutes,
            after = waiting[it.id].orEmpty(),
        )
    }
}

/** Open tasks on this phone with no due date: they count when a dated one waits for them. */
fun undatedDue(owned: List<OwnedTaskEntity>): List<Due> {
    val waiting = ownedWaiting(owned)
    return owned.filter { it.remainingDurationMillis > 0 && it.deadlineEpochMillis == null }
        .map { it.toDue(Instant.MAX, waiting[it.id].orEmpty()) }
}

/** A task that is short of time: its title, and the title with how late it would be. */
data class ShortTask(val title: String, val reason: String)

/** Upcoming work that cannot be finished in time with [hours]. Overdue work
 * is reported separately but still uses up hours. */
fun shortOfTime(assignments: List<Assignment>, now: LocalDateTime, hours: WorkHours, zone: ZoneId = ZoneId.systemDefault(), busy: List<TimeSpan> = emptyList(), undated: List<Due> = emptyList()): List<ShortTask> {
    val start = now.atZone(zone).toInstant()
    val due = assignments.withIndex().filter { (it.value.remainingMin ?: 0.0) > 0 && it.value.dueInHours != null }
    fun after(hoursFromNow: Double) = start.plusSeconds((hoursFromNow * 3600).toLong())
    fun key(entry: IndexedValue<Assignment>) = entry.value.id ?: "#${entry.index}"
    val verdicts = fits(
        due.map {
            Due(key(it), Duration.ofMinutes(it.value.remainingMin!!.toLong()),
                after(it.value.dueInHours!!), it.value.startsInHours?.let(::after) ?: start, it.value.priority, it.value.hours,
                list = it.value.list, bufferBefore = Duration.ofMinutes(it.value.bufferMinutes.toLong()),
                after = it.value.after)
        } + undated,
        start, hours, zone, busy,
    )
    return due.mapNotNull { entry ->
        val fit = verdicts.getValue(key(entry))
        if (!fit.short || fit.overdue) return@mapNotNull null
        val title = entry.value.title ?: ""
        entry.value.dueInHours!! to ShortTask(title, "$title, ${fit.howShort().replaceFirstChar { it.lowercase() }}")
    }.sortedBy { it.first }.map { it.second }
}
