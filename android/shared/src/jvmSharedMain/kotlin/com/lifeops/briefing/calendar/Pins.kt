package com.lifeops.briefing.calendar

import com.lifeops.briefing.scheduling.Due
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.mergedSpans
import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/*
 * Times a task is locked to, kept in SyncTask.pinnedBlocksJson as
 * [{"start":millis,"end":millis}]. A pinned time is work the planner does not
 * place again: what is left over of the task still finds its own time.
 * One with "done":true was only kept to show when a task was finished; it
 * counts while the task is finished and not once it is opened again.
 */

/** What cannot be read is left out. */
fun pins(json: String, finished: Boolean = false): List<TimeSpan> {
    val array = try { JSONArray(json) } catch (e: JSONException) { return emptyList() }
    return (0 until array.length()).mapNotNull { i ->
        val o = array.optJSONObject(i)?.takeIf { finished || !it.optBoolean("done") } ?: return@mapNotNull null
        val start = o.optLong("start", -1)
        val end = o.optLong("end", -1)
        if (start < 0 || end <= start) null else TimeSpan(Instant.ofEpochMilli(start), Instant.ofEpochMilli(end))
    }.sortedBy { it.start }
}

fun encodePins(spans: List<TimeSpan>, done: Boolean = false): String = JSONArray(spans.sortedBy { it.start }.map {
    JSONObject().put("start", it.start.toEpochMilli()).put("end", it.end.toEpochMilli())
        .apply { if (done) put("done", true) }
}).toString()

val SyncTask.pinned: List<TimeSpan> get() = pins(pinnedBlocksJson, completed)

private fun total(spans: List<TimeSpan>): Duration = spans.fold(Duration.ZERO) { sum, it -> sum + it.duration }

/** Work still to be placed by the planner: what is left, less what is locked. */
fun SyncTask.unpinned(): Duration =
    maxOf(Duration.ZERO, Duration.ofMillis(remainingDurationMillis) - total(pinned))

/** What the planner is given once locked times are taken out of the day. */
data class AroundPins(val due: List<Due>, val busy: List<TimeSpan>, val limit: Duration?)

/**
 * [due] and [busy] with [tasks]' locked times taken out: they are busy, count
 * towards [date]'s maximum [limit], and a task waiting for a locked one starts
 * after its lock ends. With nothing locked everything is returned unchanged.
 */
fun aroundPins(
    due: List<Due>, tasks: List<SyncTask>, busy: List<TimeSpan>, limit: Duration?, date: LocalDate, zone: ZoneId,
): AroundPins {
    val locked = tasks.filterNot { it.completed }.associate { it.id to it.pinned }.filterValues { it.isNotEmpty() }
    if (locked.isEmpty()) return AroundPins(due, busy, limit)
    val byId = tasks.associateBy { it.id }
    // Locked work with nothing left over is not the planner's any more.
    val done = locked.keys.filterTo(mutableSetOf()) { byId.getValue(it).unpinned() == Duration.ZERO }
    val kept = due.filter { it.id !in done }.map { task ->
        val after = task.after.filter { it in done }
        val left = byId[task.id]?.unpinned()?.takeIf { task.id in locked } ?: task.remaining
        task.copy(
            remaining = left,
            earliest = after.fold(task.earliest) { earliest, id -> maxOf(earliest, locked.getValue(id).last().end) },
            after = task.after - after.toSet(),
        )
    }
    val from = date.atStartOfDay(zone).toInstant()
    val to = date.plusDays(1).atStartOfDay(zone).toInstant()
    val spans = locked.values.flatten()
    val today = spans.filter { it.start < to && it.end > from }
        .map { TimeSpan(maxOf(it.start, from), minOf(it.end, to)) }
    return AroundPins(kept, mergedSpans(busy + spans), limit?.let { maxOf(Duration.ZERO, it - total(today)) })
}

/** A day's [plan] with the locked times still ahead on [date] put back in, by start. */
fun withPins(
    plan: List<Pair<String, TimeSpan>>, tasks: List<SyncTask>, date: LocalDate, now: Instant, zone: ZoneId,
): List<Pair<String, TimeSpan>> {
    val from = date.atStartOfDay(zone).toInstant()
    val to = date.plusDays(1).atStartOfDay(zone).toInstant()
    val locked = tasks.filterNot { it.completed }.flatMap { task ->
        task.pinned.filter { it.end > maxOf(now, from) && it.start < to }.map { task.id to it }
    }
    return if (locked.isEmpty()) plan else (plan + locked).sortedBy { it.second.start }
}
