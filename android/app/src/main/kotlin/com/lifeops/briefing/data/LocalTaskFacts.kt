package com.lifeops.briefing.data

import com.lifeops.briefing.Assignment
import com.lifeops.briefing.RawTaskItem
import com.lifeops.briefing.scheduling.Due
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.fits
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

const val FLOWSAVVY_SOURCE = "flowsavvy"

/** FlowSavvy ids that have a copy on this phone. The copy wins, open or done. */
fun supersededRemoteIds(owned: List<OwnedTaskEntity>): Set<String> =
    owned.filter { it.sourceProvider == FLOWSAVVY_SOURCE }.mapNotNull { it.sourceId }.toSet()

/** [remote] tasks plus the open ones on this phone, each counted once. */
fun withOwnedTasks(remote: List<RawTaskItem>, owned: List<OwnedTaskEntity>, zone: ZoneId = ZoneId.systemDefault()): List<RawTaskItem> {
    val superseded = supersededRemoteIds(owned)
    return remote.filterNot { it.id in superseded } + owned.filter { it.remainingDurationMillis > 0 }.map {
        RawTaskItem(
            id = it.id, title = it.title,
            dueDateTime = it.deadlineEpochMillis?.let { due -> LocalDateTime.ofInstant(Instant.ofEpochMilli(due), zone).toString() },
            durationMinutes = (it.estimatedDurationMillis / 60_000).toInt(),
            progressMinutes = ((it.estimatedDurationMillis - it.remainingDurationMillis) / 60_000).toInt(),
        )
    }
}

/** Titles of upcoming work that cannot be finished in time at [hoursPerDay]. Overdue work
 * is reported separately but still uses up hours. */
fun shortOfTimeTitles(assignments: List<Assignment>, now: LocalDateTime, hoursPerDay: Int, zone: ZoneId = ZoneId.systemDefault(), busy: List<TimeSpan> = emptyList()): List<String> {
    val start = now.atZone(zone).toInstant()
    val due = assignments.withIndex().filter { (it.value.remainingMin ?: 0.0) > 0 && it.value.dueInHours != null }
    val verdicts = fits(
        due.map {
            Due(it.index.toString(), Duration.ofMinutes(it.value.remainingMin!!.toLong()),
                start.plusSeconds((it.value.dueInHours!! * 3600).toLong()))
        },
        start, Duration.ofHours(hoursPerDay.toLong()), zone, busy,
    )
    return due.filter { verdicts.getValue(it.index.toString()).let { fit -> fit.short && !fit.overdue } }
        .sortedBy { it.value.dueInHours }.map { it.value.title ?: "" }
}
