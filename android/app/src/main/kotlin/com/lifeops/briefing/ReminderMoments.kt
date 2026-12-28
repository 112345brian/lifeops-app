package com.lifeops.briefing

import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.data.ownedFits
import com.lifeops.briefing.availability.RoutineGate
import com.lifeops.briefing.data.toRoutine
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * One calendar entry that should exist. A null [start] is a moment already
 * reached and still true: an entry made for it earlier stays, none is made.
 */
internal data class Moment(
    val key: String,
    val title: String,
    val start: Instant?,
    /** What it was made for; a kept entry with another stamp is dropped. */
    val stamp: String,
    /** A deadline has no notification of its own, so its alert never doubles one. */
    val isDeadline: Boolean = false,
)

private val HORIZON = Duration.ofDays(60)

/** Deadlines, and the first time each task turns tight or short. Pure. */
internal fun taskMoments(
    tasks: List<OwnedTaskEntity>, hours: WorkHours, now: Instant, zone: ZoneId, busy: List<TimeSpan> = emptyList(),
): List<Moment> {
    val open = tasks.filter { !it.completed && it.deadlineEpochMillis != null }
    val seen = HashMap<Long, Map<String, Int>>()
    val floor = now.epochSecond / 60
    fun level(id: String, minute: Long) = seen.getOrPut(minute) {
        ownedFits(tasks, hours, Instant.ofEpochSecond(minute * 60), zone, busy)
            .mapValues { (_, fit) -> if (fit.overdue) 0 else if (fit.short) 2 else if (fit.tight) 1 else 0 }
    }[id] ?: 0

    val current = ownedFits(tasks, hours, now, zone, busy)
    val end = now.plus(HORIZON).epochSecond / 60
    return open.flatMap { task ->
        val deadline = Instant.ofEpochMilli(task.deadlineEpochMillis!!)
        val stamp = task.deadlineEpochMillis.toString()
        val out = mutableListOf(Moment("due:${task.id}", task.title, deadline, stamp, isDeadline = true))
        val fit = current[task.id] ?: return@flatMap out
        if (fit.overdue) return@flatMap out
        val nowLevel = if (fit.short) 2 else if (fit.tight) 1 else 0
        // Just before the deadline, since at it the task reads as overdue instead.
        val limit = minOf(end, deadline.epochSecond / 60 - 1)
        // Time only runs out, so the first moment a level is reached can be bisected.
        fun first(wanted: Int): Long? {
            if (limit <= floor || level(task.id, limit) < wanted) return null
            var low = floor
            var high = limit
            while (high - low > 1) {
                val middle = (low + high) / 2
                if (level(task.id, middle) >= wanted) high = middle else low = middle
            }
            return high
        }
        val tight = if (nowLevel == 0) first(1) else null
        val short = if (nowLevel < 2) first(2) else null
        fun add(kind: String, label: String, start: Long?) = out.add(
            Moment("$kind:${task.id}", "${task.title} · $label", start?.let { Instant.ofEpochSecond(it * 60) }, stamp),
        )
        if (nowLevel == 1) add("tight", "Tight", null)
        // Both at once is one moment: the stronger one.
        if (tight != null && tight != short) add("tight", "Tight", tight)
        if (nowLevel == 2) add("short", "Short", null)
        if (short != null) add("short", "Short", short)
        out
    }
}

/** Saved routines plus the defaults not saved yet. */
internal suspend fun routinesWithDefaults(db: LifeOpsDatabase): List<RoutineEntity> {
    val saved = db.routineDao().getAll()
    return saved + RoutineDefaults.ALL.filter { d -> saved.none { it.id == d.id } }
}

/**
 * The morning a routine that notifies next comes due. Only those counted from
 * the last completion have a date; "N in any period" ones are left out.
 */
internal suspend fun routineMoments(
    db: LifeOpsDatabase, now: Instant, zone: ZoneId,
    /** Routines the rule script will have stopped asking about at a given moment. */
    silenced: suspend (Instant) -> Set<String> = { emptySet() },
): List<Moment> = routinesWithDefaults(db).mapNotNull { entity ->
    if (entity.onDue != RoutineEntity.ON_DUE_NOTIFY) return@mapNotNull null
    // A windowed routine has its one reminder when the window opens.
    val gate = RoutineGate.of(entity.constraintsJson)
    if (gate.windowed) return@mapNotNull null
    val routine = entity.toRoutine()
    if (routine.anchor != Anchor.SINCE_LAST) return@mapNotNull null
    val done = db.historyEventDao().getTimestampsIsoForDomain(entity.id)
    val last = done.maxOfOrNull { it.take(10) }?.let(java.time.LocalDate::parse) ?: return@mapNotNull null
    val day = nextDueDate(routine, last)
    if (entity.endsOn?.let { day.toString() > it } == true || RoutineRemoval.countReached(db, entity)) {
        return@mapNotNull null
    }
    val at = day.atTime(MORNING, 0)
    if (!gate.openAt(at)) return@mapNotNull null
    val skips = db.historyEventDao().getTimestampsIsoForDomain("${entity.id}_skip")
    if (isSkipped(routine.times, routine.perDays, skips, done, at)) return@mapNotNull null
    if (entity.id in silenced(at.atZone(zone).toInstant())) return@mapNotNull null
    Moment("routine:${entity.id}:$day", entity.title.ifBlank { entity.id }, at.atZone(zone).toInstant(), day.toString())
}
