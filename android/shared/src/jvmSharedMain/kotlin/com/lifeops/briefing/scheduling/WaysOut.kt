package com.lifeops.briefing.scheduling

import com.lifeops.briefing.calendar.ignoredIds
import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/*
 * What a way out of a short task would do, worked out before anything is saved.
 */

private val DEFAULT_DUE: LocalTime = LocalTime.of(17, 0)
private const val LATEST_DAYS = 365L
private val STEP: Duration = Duration.ofMinutes(30)
private const val MOST_STEPS = 32 // 16 hours

/** [date] at the time of day [task] is already due, or 17:00. */
fun dueOn(task: SyncTask, date: LocalDate, zone: ZoneId): Long {
    val time = task.deadlineEpochMillis?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalTime() } ?: DEFAULT_DUE
    return date.atTime(time).atZone(zone).toInstant().toEpochMilli()
}

fun withDeadline(tasks: List<SyncTask>, id: String, deadline: Long): List<SyncTask> =
    tasks.map { if (it.id == id) it.copy(deadlineEpochMillis = deadline) else it }

/** The first date after today and the present deadline by which [id] fits; null if none within a year. */
fun firstFit(
    tasks: List<SyncTask>, id: String, hours: WorkHours, now: Instant, zone: ZoneId, busy: List<TimeSpan> = emptyList(),
): LocalDate? {
    val task = tasks.find { it.id == id } ?: return null
    val today = now.atZone(zone).toLocalDate()
    val due = task.deadlineEpochMillis?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
    val start = maxOf(today, due ?: today).plusDays(1)
    fun fitsBy(days: Long) =
        syncFits(withDeadline(tasks, id, dueOn(task, start.plusDays(days), zone)), hours, now, zone, busy)[id]?.short == false
    if (!fitsBy(LATEST_DAYS)) return null
    // A later deadline never offers less time, so halving finds the first.
    var low = 0L
    var high = LATEST_DAYS
    while (low < high) {
        val middle = (low + high) / 2
        if (fitsBy(middle)) high = middle else low = middle + 1
    }
    return start.plusDays(low)
}

/** What moving [id] to [deadline] does: its own verdict, and any task it newly makes short. */
fun laterOutcome(
    tasks: List<SyncTask>, id: String, deadline: Long, hours: WorkHours, now: Instant, zone: ZoneId, busy: List<TimeSpan>,
): String {
    val before = syncFits(tasks, hours, now, zone, busy)
    val after = syncFits(withDeadline(tasks, id, deadline), hours, now, zone, busy)
    fun title(other: String) = tasks.find { it.id == other }?.title
    val spoiled = after.filter { (other, fit) -> other != id && fit.short && before[other]?.short != true }.keys
    return listOfNotNull(
        after[id]?.label(id, ::title),
        spoiled.mapNotNull(::title).takeIf { it.isNotEmpty() }?.let { "Now short: " + it.joinToString(", ") },
    ).joinToString(" · ")
}

/** What dropping [id] frees, and how many tasks are still short after. */
fun dropOutcome(
    tasks: List<SyncTask>, id: String, hours: WorkHours, now: Instant, zone: ZoneId, busy: List<TimeSpan>,
): String {
    val left = tasks.filter { it.id != id }
    val short = syncFits(left, hours, now, zone, busy).values.count { it.short && !it.released }
    val freed = tasks.find { it.id == id }?.let { Duration.ofMillis(it.remainingDurationMillis).words() }
    return listOfNotNull(freed?.let { "Frees $it" }, if (short == 0) "Everything fits" else "Still short: $short")
        .joinToString(" · ")
}

/** What more time would do for [id]: for the daily max, the least that is enough. */
fun hoursOutcome(
    limit: Limit, tasks: List<SyncTask>, id: String, hours: WorkHours, now: Instant, zone: ZoneId, busy: List<TimeSpan>,
): String {
    val owed = owedTasks(tasks, ignoredIds(tasks, busy, hours, now, zone))
    if (limit == Limit.DailyMax) {
        // Every day gets at least this; a weekday given more keeps it.
        fun enough(max: Duration) = fits(
            owed, now, hours.copy(perDay = maxOf(hours.perDay, max), weekly = hours.weekly.mapValues { maxOf(it.value, max) }),
            zone, busy,
        )[id]?.short == false
        val first = (1..MOST_STEPS).firstOrNull { enough(STEP.multipliedBy(it.toLong())) }
        return first?.let { "${STEP.multipliedBy(it.toLong()).words()} a day fits" } ?: "Still short at 16 h a day"
    }
    val fit = fitsWithout(limit, owed, now, hours, zone, busy)[id]
    val without = when (limit) {
        Limit.DayOff -> "Without days off"
        Limit.Events -> "Without events"
        else -> "At any time"
    }
    return "$without: " + if (fit == null || !fit.short) "fits" else "short ${fit.spare.words()}"
}

/** Tasks missed lately, newest first: each is asked about until it gets a new date, is done or is dropped.
 * A repeat that moves on by itself is not asked about. */
fun missedTasks(tasks: List<SyncTask>, now: Instant): List<SyncTask> = tasks
    .filter { task ->
        isOverdue(task, now) && task.remainingDurationMillis > 0 && !task.dropIfMissed &&
            task.deadlineEpochMillis!! >= now.minus(MISSED_FOR).toEpochMilli()
    }
    .sortedWith(compareByDescending<SyncTask> { it.deadlineEpochMillis }.thenBy { it.id })

/** Open tasks worth a weekly look: overdue, short of time, or lingering. */
fun sweepTasks(
    tasks: List<SyncTask>, verdicts: Map<String, Fit>, now: Instant, prefer: Prefer = Prefer.PRIORITY,
): List<SyncTask> =
    inTaskOrder(tasks, prefer).filter { task ->
        !task.completed && task.remainingDurationMillis > 0 &&
            (verdicts[task.id]?.short == true || isOverdue(task, now) || isLingering(task, now))
    }

fun isOverdue(task: SyncTask, now: Instant): Boolean =
    !task.completed && task.deadlineEpochMillis?.let { it <= now.toEpochMilli() } == true

fun isLingering(task: SyncTask, now: Instant): Boolean =
    isLingering(task.deadlineEpochMillis, task.earliestStartEpochMillis, task.completed, now.toEpochMilli())

/** "Next 7 days: 11 h due, 15 h free". */
fun weekLine(days: List<DayLoad>): String {
    val due = days.fold(Duration.ZERO) { sum, day -> sum + day.due }
    val free = days.fold(Duration.ZERO) { sum, day -> sum + day.free }
    return "Next ${days.size} days: ${due.words()} due, ${free.words()} free"
}

/** Whether, by each day, more has come due than there was time for. */
fun overBy(days: List<DayLoad>): List<Boolean> {
    var left = Duration.ZERO
    return days.map { day ->
        left += day.free - day.due
        left.isNegative
    }
}
