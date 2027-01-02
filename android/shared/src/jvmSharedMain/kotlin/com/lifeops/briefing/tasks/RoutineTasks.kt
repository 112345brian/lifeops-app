package com.lifeops.briefing.tasks

import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.dayEntries
import com.lifeops.briefing.sync.daysJson
import com.lifeops.briefing.data.previousInstanceId
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

/*
 * A routine is a repeating task. Its series id is "routine:<routine id>", its
 * title and cadence are the task's own, its done and skipped days are
 * [SyncTask.daysJson], and what a task has no field for is [RoutineSettings].
 */

const val NOTIFY = "notify"
const val SCHEDULE = "schedule_task"
const val DONE_DAY = "done"
const val SKIP_DAY = "skip"

/** What [SyncTask.routineJson] holds. */
data class RoutineSettings(
    /** The routine's own id ("gym", "partner"), which rules, widgets and behaviours go by. */
    val id: String,
    /** [NOTIFY] or [SCHEDULE]. */
    val onDue: String = NOTIFY,
    /** "window" or "since_last". */
    val anchor: String = "window",
    /** The routine's open-ended settings (window, notBefore, floor, max_consecutive) as JSON. */
    val constraints: String? = null,
    /** Switched off: kept with its history, used by nothing. */
    val off: Boolean = false,
) {
    fun toJson(): String = JSONObject().put("id", id).put("onDue", onDue).put("anchor", anchor)
        .putOpt("constraints", constraints).apply { if (off) put("off", true) }.toString()

    companion object {
        fun parse(json: String?): RoutineSettings? = if (json == null) null else runCatching {
            val o = JSONObject(json)
            RoutineSettings(
                o.getString("id").also { require(it.isNotBlank()) }, o.optString("onDue", NOTIFY),
                o.optString("anchor", "window"), o.optString("constraints").takeIf { o.has("constraints") },
                o.optBoolean("off"),
            )
        }.getOrNull()
    }
}

val SyncTask.routine: RoutineSettings? get() = RoutineSettings.parse(routineJson)

fun routineTaskId(routineId: String): String = "routine:$routineId"

/** One task per routine: its unfinished instance, or the last one where the series has ended. */
fun routineTasks(tasks: List<SyncTask>): List<SyncTask> {
    fun number(id: String) = if (previousInstanceId(id) == null) 0 else id.substringAfterLast('~').toInt()
    return tasks.filter { it.routine != null }.groupBy { it.routine!!.id }.toSortedMap().values.map { series ->
        series.filter { !it.completed }.maxByOrNull { number(it.id) } ?: series.maxBy { number(it.id) }
    }
}

fun routineTaskOf(tasks: List<SyncTask>, routineId: String): SyncTask? =
    routineTasks(tasks).find { it.routine?.id == routineId }

/** The task with [day] marked [DONE_DAY] or [SKIP_DAY], or unmarked by a blank [mark]. */
fun SyncTask.marked(day: LocalDate, mark: String): SyncTask =
    copy(daysJson = daysJson(dayEntries(daysJson) + (day.toString() to mark)))

fun SyncTask.skippedDays(): Set<LocalDate> =
    dayEntries(daysJson).filterValues { it == SKIP_DAY }.keys.mapNotNullTo(mutableSetOf()) {
        runCatching { LocalDate.parse(it) }.getOrNull()
    }

/**
 * The open task for a routine carried over from the old store. The same input
 * always makes the same id and fields, so carrying it over twice changes nothing.
 * [endAfter] counts the completions still wanted.
 */
fun routineTask(
    settings: RoutineSettings,
    title: String,
    times: Int,
    perDays: Int,
    doneDays: Set<LocalDate> = emptySet(),
    skipDays: Set<LocalDate> = emptySet(),
    endsOn: LocalDate? = null,
    endAfter: Int? = null,
    today: LocalDate,
    zone: ZoneId = ZoneId.systemDefault(),
): SyncTask {
    val every = perDays.coerceAtLeast(1)
    val rule = Recurrence(every, Recurrence.Unit.DAY, afterDone = true, until = endsOn, count = endAfter?.coerceAtLeast(1))
        .timesPer(times)
    // Open today while completions are owed, else when the oldest one counted leaves.
    val recent = doneDays.filter { it > today.minusDays(every.toLong()) }.sorted()
    val opens = if (recent.size < rule.times) today else recent[recent.size - rule.times].plusDays(every.toLong())
    val days = skipDays.associate { it.toString() to SKIP_DAY } + doneDays.associate { it.toString() to DONE_DAY }
    return SyncTask(
        id = routineTaskId(settings.id),
        title = title.filterNot { it.isISOControl() }.trim().ifEmpty { settings.id },
        // A task needs an estimate; only one that books work takes that time.
        estimatedDurationMillis = if (settings.onDue == SCHEDULE) 3_600_000L else 60_000L,
        noOwnWork = settings.onDue != SCHEDULE,
        earliestStartEpochMillis = opens.atStartOfDay(zone).toInstant().toEpochMilli(),
        recurrenceJson = rule.toJson(),
        routineJson = settings.toJson(),
        daysJson = daysJson(days),
    )
}
