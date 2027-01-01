package com.lifeops.briefing

import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.TodayEvent
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId
import com.lifeops.briefing.scheduling.CalendarEvent
import com.lifeops.briefing.scheduling.TimeSpan

/** One `scheduleItems[]` entry from FlowSavvy's `get_schedule` response --
 * matches the fields `gather.py`'s `next_tasks_input`/`today_events_input`
 * actually read (verified against that source directly), nothing more. */
data class RawScheduleItem(
    val itemId: String?,
    val itemType: String?,
    val title: String?,
    val startTime: String?,
    val allDay: Boolean = false,
    val completed: Boolean = false,
    val thisPartCompleted: Boolean = false,
    val endTime: String? = null,
)

/** One `items[]` entry from FlowSavvy's `list_items(itemType="task", ...)`
 * response -- matches the fields `gather.py`'s `homework_input`/
 * `deadline_input` actually read. */
data class RawTaskItem(
    val id: String?,
    val title: String?,
    val dueDateTime: String?,
    val durationMinutes: Int?,
    val progressMinutes: Int?,
    val completed: Boolean = false,
    /** When work can start, as local date-time text; null means now. */
    val earliestDateTime: String? = null,
    val priority: Int = 0,
    /** Weekly scheduling hours, for tasks kept on the phone. */
    val hours: String? = null,
    /** The list it is filed in, for tasks kept on the phone. */
    val list: String? = null,
    /** Buffers before and after together, for tasks kept on the phone. */
    val bufferMinutes: Int = 0,
    /** Ids of open tasks this one waits for, for tasks kept on the phone. */
    val after: List<String> = emptyList(),
)

data class FlowSavvyFetchResult(
    val scheduleItems: List<RawScheduleItem>,
    val incompleteTasks: List<RawTaskItem>,
)

/** Testability seam: a real implementation ([RealFlowSavvyFetch]) wraps
 * [FlowSavvyClient]; tests supply a fake returning fixture data built
 * in-memory, with no network/mock-server dependency. */
fun interface FlowSavvyFetch {
    fun fetch(now: LocalDateTime): FlowSavvyFetchResult
}

/**
 * The [FlowSavvyFetch] [LifeOpsComputeWorker.doComputeTick] hands to
 * [runComputeTick] when FlowSavvy isn't configured yet -- an explicit "zero
 * schedule items, zero incomplete tasks" result, NOT a skip of the tick
 * itself.
 *
 * Before this fix, an unconfigured FlowSavvy made `doComputeTick` return
 * `Result.success()` immediately, which skipped [runComputeTick] /
 * [applyComputeTickResult] entirely -- not just the FlowSavvy-dependent
 * facts inside them. That left whatever [BriefingState] happened to already
 * be persisted in `BRIEFING_JSON` (potentially written by a much older
 * build, or by the legacy `BriefingState.fromApiResponse` FCM-push path
 * before `AttentionReason.title` existed in that JSON shape) sitting there
 * forever, un-regenerated -- confirmed live-device as four "coursework"
 * reason cards with a null `title` (see `ui/AttentionScreen.kt`'s
 * `reason.title ?: reason.domain` fallback rendering the bare domain word)
 * and a blank Today-tab headline.
 *
 * Using this empty fetch instead means [runComputeTick] always runs and
 * always writes a REAL, correctly-titled `attention_state`/`reasons`/
 * `headline` -- just a narrower one than when FlowSavvy is available: no
 * coursework facts (nothing to derive them from without FlowSavvy's task
 * list), but still real gym/social/meal/money/system-health facts, all of
 * which are already local-only (Room + [WidgetConfigStore]/YNAB refresh),
 * exactly as this file's top-level kdoc's "## FlowSavvy config" section
 * documents.
 */
object EmptyFlowSavvyFetch : FlowSavvyFetch {
    override fun fetch(now: LocalDateTime): FlowSavvyFetchResult = FlowSavvyFetchResult(
        scheduleItems = emptyList(),
        incompleteTasks = emptyList(),
    )
}

/** has()-and-not-null()-safe String read -- `optString` on an explicit JSON
 * `null` (FlowSavvy leaves `dueDateTime`/`startTime` explicitly null for
 * plenty of real items, e.g. an auto-scheduled task with no fixed start yet)
 * returns the literal STRING `"null"` (non-empty), not Kotlin `null` --
 * same hazard `BriefingState.kt`'s own `optStringOrNull` documents and
 * guards against. Guarding it here too rather than relying on the
 * accidental save of a downstream `LocalDateTime.parse("null")` throwing and
 * being caught. */
private fun JSONObject.optStringOrNull(key: String): String? =
    if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

fun parseScheduleItem(o: JSONObject): RawScheduleItem = RawScheduleItem(
    itemId = o.optStringOrNull("itemId"),
    itemType = o.optStringOrNull("itemType"),
    title = o.optStringOrNull("title"),
    startTime = o.optStringOrNull("startTime"),
    allDay = o.optBoolean("allDay", false),
    completed = o.optBoolean("completed", false),
    thisPartCompleted = o.optBoolean("thisPartCompleted", false),
    endTime = o.optStringOrNull("endTime"),
)

fun parseTaskItem(o: JSONObject): RawTaskItem = RawTaskItem(
    id = o.optStringOrNull("id"),
    title = o.optStringOrNull("title"),
    dueDateTime = o.optStringOrNull("dueDateTime"),
    durationMinutes = if (o.has("durationMinutes") && !o.isNull("durationMinutes")) o.optInt("durationMinutes") else null,
    progressMinutes = if (o.has("progressMinutes") && !o.isNull("progressMinutes")) o.optInt("progressMinutes") else null,
    completed = o.optBoolean("completed", false),
    earliestDateTime = o.optStringOrNull("canBeStartedAt"),
    priority = flowSavvyPriority(o.optStringOrNull("priority")),
)

/** FlowSavvy's "low", "normal", "high" and "asap" on this app's -1 to 2. */
fun flowSavvyPriority(name: String?): Int = when (name) {
    "asap" -> 2
    "high" -> 1
    "low" -> -1
    else -> 0
}

/** Real network-backed [FlowSavvyFetch]. Mirrors `gather.py`'s
 * `_upcoming_schedule` (21-day window) and `deadline_input`'s
 * `list_items(itemType="task", completed=False)` fetch shapes exactly. */
class RealFlowSavvyFetch(private val client: FlowSavvyClient) : FlowSavvyFetch {
    override fun fetch(now: LocalDateTime): FlowSavvyFetchResult {
        val start = now.toLocalDate().toString()
        val end = now.toLocalDate().plusDays(21).toString()
        val scheduleArr = client.getSchedule(start, end).optJSONArray("scheduleItems") ?: JSONArray()
        val scheduleItems = (0 until scheduleArr.length()).map { parseScheduleItem(scheduleArr.getJSONObject(it)) }

        val tasksArr = client.listItems(mapOf("itemType" to "task", "completed" to false)).optJSONArray("items") ?: JSONArray()
        val tasks = (0 until tasksArr.length()).map { parseTaskItem(tasksArr.getJSONObject(it)) }

        return FlowSavvyFetchResult(scheduleItems, tasks)
    }
}

// ---------------------------------------------------------------------
// Pure compute helpers -- each directly unit-testable, no Android/Room/
// network dependency.
// ---------------------------------------------------------------------

/** ISO-8601 local date-time truncated to whole seconds, e.g.
 * "2026-08-02T14:05:00" -- matches Python's `now.isoformat(timespec="seconds")`
 * closely enough that lexical string comparison agrees with chronological
 * order (both zero-pad every field), which is exactly what
 * `next_tasks_input`'s `st < now.isoformat(...)` filter relies on. Plain
 * `LocalDateTime.toString()` is NOT used here because it omits the seconds
 * field when they're zero, which would break that same lexical comparison. */
fun isoSeconds(dt: LocalDateTime): String {
    val d = dt.toLocalDate()
    val t = dt.toLocalTime().withNano(0)
    return "%04d-%02d-%02dT%02d:%02d:%02d".format(d.year, d.monthValue, d.dayOfMonth, t.hour, t.minute, t.second)
}

/** Ports `gather.py`'s `next_tasks_input`: the next [n] incomplete,
 * non-all-day, future-starting tasks across the whole schedule window,
 * sorted by real start time. */
fun nextTasksFromSchedule(items: List<RawScheduleItem>, now: LocalDateTime, n: Int = 3): List<NextTask> {
    val nowIso = isoSeconds(now)
    return items.asSequence()
        .filter { it.itemType == "task" && !it.allDay && !it.completed && !it.thisPartCompleted }
        .mapNotNull { i -> i.startTime?.takeIf { it >= nowIso }?.let { st -> Triple(i.itemId, i.title, st) } }
        .sortedBy { it.third }
        // A task split into parts is one task.
        .distinctBy { it.first ?: it.second }
        .take(n)
        .map { NextTask(id = it.first ?: "", title = it.second ?: "", start = it.third) }
        .toList()
}

/** Ports `gather.py`'s `today_events_input`: today's real (timed) events
 * across the whole schedule window, sorted by start time. */
fun todayEventsFromSchedule(items: List<RawScheduleItem>, now: LocalDateTime, n: Int = 5): List<TodayEvent> {
    val today = now.toLocalDate().toString()
    return items.asSequence()
        .filter { it.itemType == "event" && !it.allDay && (it.startTime ?: "").startsWith(today) }
        .sortedBy { it.startTime ?: "" }
        .take(n)
        .map { TodayEvent(title = it.title ?: "", start = it.startTime) }
        .toList()
}

/**
 * The schedule's events from today on, as calendar events. One with no usable end
 * lasts an hour; an all-day one, its day.
 */
fun upcomingEventsFromSchedule(items: List<RawScheduleItem>, now: LocalDateTime, zone: ZoneId): List<CalendarEvent> {
    fun parse(text: String?) = text?.let { runCatching { LocalDateTime.parse(it.take(19)) }.getOrNull() }
    val today = now.toLocalDate()
    return items.filter { it.itemType == "event" }.mapNotNull { item ->
        val start = parse(item.startTime) ?: return@mapNotNull null
        if (start.toLocalDate() < today) return@mapNotNull null
        val from = if (item.allDay) start.toLocalDate().atStartOfDay() else start
        val to = if (item.allDay) from.plusDays(1) else parse(item.endTime)?.takeIf { it > from } ?: from.plusHours(1)
        CalendarEvent(item.title ?: "", TimeSpan(from.atZone(zone).toInstant(), to.atZone(zone).toInstant()), item.allDay, !item.allDay)
    }.sortedBy { it.span.start }
}
