package com.lifeops.briefing.reports

import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.DefaultPartRules
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/* What the reports say (issue #36). All pure. A date that was never noted stays unknown: it is
 * counted apart and never guessed. */

/** The estimate of the work [this] holds itself; its parts have theirs. */
val SyncTask.ownEstimateMillis: Long get() = if (noOwnWork) 0L else estimatedDurationMillis

/** Sums over [tasks], each id counted once. */
data class WorkTotals(val tasks: Int, val done: Int, val estimateMillis: Long, val spentMillis: Long)

fun totals(tasks: Collection<SyncTask>): WorkTotals {
    val once = tasks.distinctBy { it.id }
    return WorkTotals(
        once.size, once.count { it.completed }, once.sumOf { it.ownEstimateMillis }, once.sumOf { it.spentDurationMillis },
    )
}

/** A task with parts: [whole] and [parts], each part once however often it occurs. */
data class Progress(val whole: SyncTask, val parts: List<SyncTask>) {
    val done: Int get() = parts.count { it.completed }

    /** The whole's own work and its parts'. */
    val work: WorkTotals get() = totals(listOf(whole) + parts)
}

/** Every task with parts, open ones first, by title. */
fun progress(tasks: List<SyncTask>): List<Progress> = tasks.mapNotNull { task ->
    DefaultPartRules.allParts(task.id, tasks).takeIf { it.isNotEmpty() }?.let { Progress(task, it) }
}.sortedWith(compareBy<Progress> { it.whole.completed }.thenBy { it.whole.title }.thenBy { it.whole.id })

/** The tasks of all of [rows], each once: what their total is over. */
fun listedTasks(rows: List<Progress>): List<SyncTask> = rows.flatMap { listOf(it.whole) + it.parts }.distinctBy { it.id }

private fun dayOf(millis: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

private fun weekOf(date: LocalDate): LocalDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

data class Week(val start: LocalDate, val finished: List<SyncTask>)

data class Throughput(
    /** Oldest first, empty weeks included, the last one holding today. */
    val weeks: List<Week>,
    /** Finished before the first week shown. */
    val earlier: List<SyncTask>,
    /** Finished, on a date never noted. */
    val unknown: List<SyncTask>,
)

fun throughput(tasks: List<SyncTask>, today: LocalDate, zone: ZoneId, weeks: Int = 8): Throughput {
    val done = tasks.filter { it.completed }.distinctBy { it.id }
    val first = weekOf(today).minusWeeks(weeks - 1L)
    val dated = done.mapNotNull { task -> task.completedAtEpochMillis?.let { weekOf(dayOf(it, zone)) to task } }
    val shown = (0 until weeks).map { offset ->
        val start = first.plusWeeks(offset.toLong())
        // One stamped by a clock ahead of this one counts in the current week.
        Week(start, dated.filter { (week, _) -> minOf(week, weekOf(today)) == start }.map { it.second })
    }
    return Throughput(
        shown, dated.filter { it.first < first }.map { it.second }, done.filter { it.completedAtEpochMillis == null },
    )
}

/** Tasks there were and tasks finished by the end of [date]. */
data class BurnPoint(val date: LocalDate, val scope: Int, val done: Int)

data class BurnUp(
    val points: List<BurnPoint>,
    /** Finished, on a date never noted: in the scope, on no point's done. */
    val doneUnknown: List<SyncTask>,
    /** Made on a date never noted: in the scope from the first point. */
    val madeUnknown: List<SyncTask>,
)

/** One point a week over [tasks], the last one today. */
fun burnUp(tasks: List<SyncTask>, today: LocalDate, zone: ZoneId, weeks: Int = 8): BurnUp {
    val once = tasks.distinctBy { it.id }
    val made = once.map { task -> task.createdAtEpochMillis?.let { dayOf(it, zone) } }
    val done = once.filter { it.completed }.map { task -> task.completedAtEpochMillis?.let { dayOf(it, zone) } }
    val points = (weeks - 1 downTo 0).map { back ->
        val date = today.minusWeeks(back.toLong())
        BurnPoint(date, made.count { it == null || it <= date }, done.count { it != null && it <= date })
    }
    return BurnUp(
        points, once.filter { it.completed && it.completedAtEpochMillis == null },
        once.filter { it.createdAtEpochMillis == null },
    )
}

/** Finished tasks with time recorded, newest finish first and unknown ones last. */
fun estimateVsSpent(tasks: List<SyncTask>): List<SyncTask> = tasks.filter { it.completed && it.spentDurationMillis > 0 }
    .distinctBy { it.id }
    .sortedWith(compareByDescending<SyncTask> { it.completedAtEpochMillis ?: Long.MIN_VALUE }.thenBy { it.title })

/** [days] from made to finished; null where either date is unknown. */
data class LeadTime(val task: SyncTask, val days: Long?)

/** Every finished task, longest first and unknown ones last. */
fun leadTimes(tasks: List<SyncTask>, zone: ZoneId): List<LeadTime> = tasks.filter { it.completed }.distinctBy { it.id }
    .map { task ->
        val made = task.createdAtEpochMillis
        val done = task.completedAtEpochMillis
        val days = if (made == null || done == null) null
        else maxOf(0, ChronoUnit.DAYS.between(dayOf(made, zone), dayOf(done, zone)))
        LeadTime(task, days)
    }
    .sortedWith(compareByDescending<LeadTime> { it.days ?: -1L }.thenBy { it.task.title })

/** Over the known ones only; null when none is known. */
fun medianDays(times: List<LeadTime>): Double? {
    val days = times.mapNotNull { it.days }.sorted()
    if (days.isEmpty()) return null
    val middle = days.size / 2
    return if (days.size % 2 == 1) days[middle].toDouble() else (days[middle - 1] + days[middle]) / 2.0
}
