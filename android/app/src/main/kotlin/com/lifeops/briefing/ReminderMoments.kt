package com.lifeops.briefing

import com.lifeops.briefing.data.hourSets
import com.lifeops.briefing.data.activeRoutines
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.data.ownedFits
import com.lifeops.briefing.availability.RoutineGate
import com.lifeops.briefing.data.toRoutine
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import org.json.JSONArray
import org.json.JSONException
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

/** One reminder a task asks for, with the moment it falls on now. */
internal data class TaskReminder(
    /** "at<millis>" or "before<minutes>": the same while the due date moves. */
    val spec: String,
    val due: Long,
    /** Counted back from the deadline. */
    val relative: Boolean,
)

private const val MOST_MINUTES_BEFORE = 366L * 24 * 60

/**
 * Reads `[{"at":ms},{"before":minutes}]`. One before the due date is left out
 * while the task has none; anything unreadable is left out too. Pure.
 */
internal fun taskReminders(json: String, deadline: Long?): List<TaskReminder> {
    val entries = try {
        JSONArray(json)
    } catch (e: JSONException) {
        return emptyList()
    }
    return (0 until entries.length()).mapNotNull { i ->
        val entry = entries.optJSONObject(i) ?: return@mapNotNull null
        val at = (entry.opt("at") as? Number)?.toLong()
        if (at != null) return@mapNotNull if (at > 0) TaskReminder("at$at", at, false) else null
        val minutes = (entry.opt("before") as? Number)?.toLong()
        if (deadline == null || minutes == null || minutes !in 0..MOST_MINUTES_BEFORE) return@mapNotNull null
        TaskReminder("before$minutes", deadline - minutes * 60_000, true)
    }.distinctBy { it.spec }
}

/** The choices on a reminder. None of them touches the task. */
internal enum class Snooze(val label: String) {
    HOUR("1 hour"), TONIGHT("Tonight"), TOMORROW("Tomorrow");

    val intentAction get() = "com.lifeops.briefing.SNOOZE_$name"
}

private const val TONIGHT_AT = 19

/** Those worth offering at [now]: no "Tonight" once the evening has come. Pure. */
internal fun snoozeChoices(now: Instant, zone: ZoneId): List<Snooze> =
    Snooze.values().filter { it != Snooze.TONIGHT || now.atZone(zone).hour < TONIGHT_AT }

/** Pure. "Tonight" pressed after the evening has come means an hour. */
internal fun snoozedUntil(choice: Snooze, now: Instant, zone: ZoneId): Instant {
    val today = now.atZone(zone).toLocalDate()
    val hour = now.plus(Duration.ofHours(1))
    return when (choice) {
        Snooze.HOUR -> hour
        Snooze.TONIGHT -> today.atTime(TONIGHT_AT, 0).atZone(zone).toInstant().takeIf { it > now } ?: hour
        Snooze.TOMORROW -> today.plusDays(1).atTime(MORNING, 0).atZone(zone).toInstant()
    }
}

/**
 * When quiet hours from [start] to [end], minutes after midnight, that hold at
 * [at] are over; null outside them. They may run past midnight. Equal ends are
 * no quiet hours. Pure.
 */
internal fun quietEndsAt(at: Instant, zone: ZoneId, start: Int, end: Int): Instant? {
    val local = at.atZone(zone)
    val minute = local.hour * 60 + local.minute
    val inside = when {
        start == end -> false
        start < end -> minute in start until end
        else -> minute >= start || minute < end
    }
    if (!inside) return null
    val day = local.toLocalDate().let { if (minute >= end) it.plusDays(1) else it }
    return day.atTime(end / 60, end % 60).atZone(zone).toInstant()
}

/**
 * The next time a reminder may have something to say: one falls due, a snooze
 * runs out, or quiet hours end. A time inside quiet hours becomes their end. Pure.
 */
internal fun nextReminderWake(
    tasks: List<OwnedTaskEntity>, snoozes: List<Long>, now: Instant, quietEnd: (Instant) -> Instant?,
): Instant? {
    val open = tasks.filter { !it.completed }
    val due = open.flatMap { taskReminders(it.remindersJson, it.deadlineEpochMillis) }.map { it.due }
    val times = (due + snoozes).filter { it > now.toEpochMilli() }.map(Instant::ofEpochMilli)
        .map { quietEnd(it) ?: it }
    // Whatever was held back is said as soon as the quiet is over.
    val held = if (open.any { it.deadlineEpochMillis != null || it.remindersJson != "[]" }) quietEnd(now) else null
    return (times + listOfNotNull(held)).minOrNull()
}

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

/** Saved routines plus the defaults not saved yet, less those switched off. */
internal suspend fun routinesWithDefaults(db: LifeOpsDatabase): List<RoutineEntity> = db.routineDao().activeRoutines()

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
    val gate = RoutineGate.of(entity.constraintsJson, db.hourSets())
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
