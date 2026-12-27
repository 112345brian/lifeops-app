package com.lifeops.briefing.data

import androidx.room.withTransaction
import com.lifeops.briefing.FlowSavvyClient
import com.lifeops.briefing.flowSavvyPriority
import com.lifeops.briefing.availability.WeeklyWindows
import org.json.JSONArray
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.Instant
import java.time.temporal.ChronoUnit
import org.json.JSONObject

private const val DEFAULT_TASK_MINUTES = 30

data class FlowSavvyImportResult(
    val added: Int,
    val finished: Int,
    /** Copies already here that gained something they lacked. */
    val filled: Int = 0,
    /** New tasks whose repeat rule could not be read; they come over once. */
    val unreadRepeats: Int = 0,
)

/** Copies FlowSavvy tasks onto the phone. It only reads. Running it again adds nothing
 * that is already here and never changes local edits; a copy whose original was since
 * finished in FlowSavvy is marked done once. A copy lacking something FlowSavvy has
 * gets it once: "filled" in its source records what was already offered, so what is
 * cleared here afterwards stays cleared. */
suspend fun importFromFlowSavvy(
    db: LifeOpsDatabase,
    list: (completed: Boolean) -> JSONObject,
    now: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
    /** FlowSavvy list ids to their names; a task in an unnamed list gets none. */
    listNames: Map<String, String> = emptyMap(),
    /** Scheduling hours by FlowSavvy id, and by list id for tasks that use their list's. */
    hoursById: Map<String, String> = emptyMap(),
    listHours: Map<String, String> = emptyMap(),
): FlowSavvyImportResult {
    // Both reads finish before anything is written, so a failed one changes nothing.
    fun items(completed: Boolean): List<JSONObject> {
        val array = list(completed).getJSONArray("items")
        return (0 until array.length()).map { array.getJSONObject(it) }
    }
    val open = items(false).distinctBy { it.text("id") }
    val closed = items(true)
    val done = closed.mapNotNull { it.text("id") }.toSet()
    // Occurrences changed on their own come as separate items; the series skips their dates.
    val moved = (open + closed).filter { it.text("parentItemId") != null }
        .groupBy({ it.text("parentItemId")!! }, { it.text("occurrenceDate") })
    val remote = open.mapNotNull { item ->
        val id = item.text("id") ?: return@mapNotNull null
        id to remoteTask(item, moved[id].orEmpty(), zone, listNames, hoursById, listHours)
    }.toMap()
    return db.withTransaction {
        val dao = db.ownedTaskDao()
        var finished = 0
        var filled = 0
        for (task in dao.getAll()) {
            if (task.sourceProvider != FLOWSAVVY_SOURCE || task.completed) continue
            val source = runCatching { JSONObject(task.sourceJson.orEmpty()) }.getOrDefault(JSONObject())
            if (task.sourceId in done) {
                if (source.optBoolean("remoteDone")) continue
                dao.update(task.copy(completed = true, sourceJson = source.put("remoteDone", true).toString()))
                finished++
                continue
            }
            val there = remote[task.sourceId] ?: continue
            val merged = task.filledFrom(there, source, now, zone)
            if (merged == task) continue
            dao.update(merged)
            if (merged.copy(sourceJson = task.sourceJson) != task) filled++
        }
        val here = dao.getAll()
        val known = supersededRemoteIds(here)
        // A series FlowSavvy gave a new id is still the one already here.
        val replaced = here.filter { !it.completed && flowSavvyOrigin(it.id).let { id -> id != null && id !in remote } }
            .mapNotNull { task -> Recurrence.parse(task.recurrenceJson)?.let { task.title to it.pattern() } }.toSet()
        var unread = 0
        val fresh = open.mapNotNull { item ->
            val id = item.text("id") ?: return@mapNotNull null
            val title = item.text("title") ?: return@mapNotNull null
            if (id in known || id in done || item.optBoolean("completed")) return@mapNotNull null
            val there = remote.getValue(id).pastSkipped(zone)
            val rule = there.rule(there.due, zone)
            if (rule != null && (title to rule.pattern()) in replaced) return@mapNotNull null
            if (rule == null && item.text("recurrenceRule") != null) unread++
            val minutes = there.minutes ?: DEFAULT_TASK_MINUTES
            // A rule that could not be read is offered again, for a version that can.
            val offered = there.offers().filter { it != "repeat" || rule != null }
            val source = JSONObject(item.toString()).put("filled", JSONArray(offered))
            OwnedTaskEntity(
                priority = there.priority,
                minimumBlockMillis = (if (there.block > 0) minOf(there.block, minutes) else 15) * 60_000L,
                wholeBlock = there.block >= minutes,
                listName = there.listName,
                hoursSpec = there.hours,
                id = "$FLOWSAVVY_SOURCE:$id", title = title,
                estimatedDurationMillis = minutes * 60_000L,
                estimateGuessed = there.minutes == null,
                completedDurationMillis = item.optInt("progressMinutes", 0).coerceIn(0, minutes - 1) * 60_000L,
                earliestStartEpochMillis = there.from ?: now,
                deadlineEpochMillis = there.due,
                recurrenceJson = rule?.let { withLead(it.toJson(), there.from, there.due, zone) },
                dropIfMissed = rule != null && there.dropIfMissed,
                sourceProvider = FLOWSAVVY_SOURCE, sourceId = id, sourceJson = source.toString(),
            )
        }
        FlowSavvyImportResult(
            added = dao.insertIfAbsent(fresh).count { it != -1L }, finished = finished,
            filled = filled, unreadRepeats = unread,
        )
    }
}

/** What one FlowSavvy task says, in this app's terms. Null or zero means it says nothing. */
private data class RemoteTask(
    val priority: Int,
    val minutes: Int?,
    val block: Int,
    val listName: String?,
    val hours: String?,
    val from: Long?,
    val due: Long?,
    val rrule: String?,
    /** Dates with no occurrence in the series: deleted, or changed on their own. */
    val skipped: Set<LocalDate>,
    val dropIfMissed: Boolean,
) {
    fun rule(anchor: Long?, zone: ZoneId): Recurrence? =
        recurrenceFromRrule(rrule, anchor?.let { day(it, zone) }, zone)?.let { rule ->
            rule.copy(except = skipped.filter { anchor == null || it > day(anchor, zone) }.toSet())
        }

    /** A series whose first date was skipped starts at its next one. */
    fun pastSkipped(zone: ZoneId): RemoteTask {
        val start = due ?: return this
        val rule = recurrenceFromRrule(rrule, day(start, zone), zone) ?: return this
        var date = day(start, zone)
        repeat(skipped.size) { if (date in skipped) date = rule.step(date) }
        val days = ChronoUnit.DAYS.between(day(start, zone), date)
        if (days == 0L) return this
        fun later(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).plusDays(days).toInstant().toEpochMilli()
        return copy(due = later(start), from = from?.let(::later))
    }

    /** The fields this task has a value for. */
    fun offers(): List<String> = listOfNotNull(
        "priority".takeIf { priority > 0 }, "block".takeIf { block > 0 }, "list".takeIf { listName != null },
        "hours".takeIf { hours != null }, "from".takeIf { from != null }, "due".takeIf { due != null },
        "repeat".takeIf { rrule != null }, "drop".takeIf { dropIfMissed },
    )

    private fun day(millis: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
}

private fun remoteTask(
    item: JSONObject, moved: List<String?>, zone: ZoneId,
    listNames: Map<String, String>, hoursById: Map<String, String>, listHours: Map<String, String>,
): RemoteTask {
    fun millis(name: String): Long? = item.text(name)?.let { value ->
        runCatching { LocalDateTime.parse(value) }.recoverCatching { LocalDate.parse(value).atTime(23, 59) }.getOrNull()
            ?.atZone(zone)?.toInstant()?.toEpochMilli()
    }
    // A fixed-time task has a start and an end instead of a due date and a duration.
    val start = millis("startDateTime")
    val end = millis("endDateTime")
    val fixed = if (start != null && end != null && end > start) ((end - start) / 60_000).toInt() else null
    val cancelled = item.optJSONArray("cancelledOccurrenceDates") ?: JSONArray()
    val dates = moved + (0 until cancelled.length()).map { cancelled.optString(it) }
    val listId = item.text("listId")
    return RemoteTask(
        priority = flowSavvyPriority(item.text("priority")),
        minutes = item.optInt("durationMinutes", 0).takeIf { it > 0 } ?: fixed?.takeIf { it > 0 },
        block = item.optInt("minLengthMinutes", 0),
        listName = listId?.let(listNames::get),
        hours = (item.text("schedulingHoursId") ?: listId?.let(listHours::get))?.let(hoursById::get),
        from = millis("canBeStartedAt") ?: start,
        due = millis("dueDateTime") ?: end,
        rrule = item.text("recurrenceRule"),
        skipped = dates.mapNotNull { date -> date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } }.toSet(),
        dropIfMissed = item.optBoolean("isAutoIgnored"),
    )
}

/** This copy with what it lacks, offering each field of [there] at most once. */
private fun OwnedTaskEntity.filledFrom(there: RemoteTask, source: JSONObject, now: Long, zone: ZoneId): OwnedTaskEntity {
    val before = source.optJSONArray("filled")
    // Every import so far brought the dates, so ones it saw and are gone now were cleared here.
    val offered = if (before != null) {
        (0 until before.length()).map { before.getString(it) }.toMutableSet()
    } else {
        listOfNotNull(
            "from".takeIf { !source.isNull("canBeStartedAt") }, "due".takeIf { !source.isNull("dueDateTime") },
        ).toMutableSet()
    }
    var task = this
    for (field in there.offers()) {
        if (!offered.add(field)) continue
        task = when {
            field == "priority" && task.priority == 0 -> task.copy(priority = there.priority)
            field == "block" && !task.wholeBlock && task.minimumBlockMillis == 15 * 60_000L -> {
                val minutes = (task.estimatedDurationMillis / 60_000).toInt().coerceAtLeast(1)
                task.copy(minimumBlockMillis = minOf(there.block, minutes) * 60_000L, wholeBlock = there.block >= minutes)
            }
            field == "list" && task.listName == null -> task.copy(listName = there.listName)
            field == "hours" && task.hoursSpec == null -> task.copy(hoursSpec = there.hours)
            field == "from" && task.earliestStartEpochMillis <= now -> task.copy(earliestStartEpochMillis = there.from!!)
            field == "due" && task.deadlineEpochMillis == null -> task.copy(deadlineEpochMillis = there.due)
            field == "repeat" && task.recurrenceJson == null -> task.copy(
                recurrenceJson = there.rule(task.deadlineEpochMillis ?: there.due, zone)
                    ?.let { withLead(it.toJson(), there.from, there.due, zone) },
            )
            // Dropping work already overdue would remove it without being asked.
            field == "drop" && task.recurrenceJson != null && (task.deadlineEpochMillis ?: now) >= now ->
                task.copy(dropIfMissed = true)
            else -> task
        }
    }
    // An unread rule is offered again, for a version that can read it.
    if (task.recurrenceJson == null && there.rrule != null && there.rule(there.due, zone) == null) offered.remove("repeat")
    if (offered.isEmpty()) return task
    if (before != null && before.length() == offered.size) return task
    return task.copy(sourceJson = source.put("filled", JSONArray(offered.sorted())).toString())
}

private fun Recurrence.pattern() =
    copy(dayOfMonth = null, leadMinutes = null, count = null, until = null, except = emptySet())

private const val PAGE_SIZE = 200
private const val MAX_PAGES = 500

/** Every page of a `GET /items` answer as one. */
fun allItems(page: (token: String?) -> JSONObject): JSONObject {
    val items = JSONArray()
    var token: String? = null
    repeat(MAX_PAGES) {
        val answer = page(token)
        val array = answer.getJSONArray("items")
        for (index in 0 until array.length()) items.put(array.get(index))
        token = answer.text("nextPageToken")
        if (token == null) return JSONObject().put("items", items)
    }
    error("FlowSavvy returned too many pages")
}

fun flowSavvyList(client: FlowSavvyClient): (Boolean) -> JSONObject = { completed ->
    allItems { token ->
        client.listItems(
            mapOf("itemType" to "task", "completed" to completed, "limit" to PAGE_SIZE, "pageToken" to token),
        )
    }
}

/** Names by id from `GET /lists`. An answer in an unexpected shape gives none. */
fun flowSavvyListNames(answer: JSONObject): Map<String, String> {
    val array = answer.optJSONArray("lists") ?: answer.optJSONArray("items") ?: return emptyMap()
    return (0 until array.length()).mapNotNull { array.optJSONObject(it) }.mapNotNull {
        val id = it.text("id") ?: return@mapNotNull null
        val name = it.text("title") ?: it.text("name") ?: return@mapNotNull null
        id to name.take(60)
    }.toMap()
}

/** Which scheduling hours each list uses by default, from `GET /lists`. */
fun flowSavvyListHours(answer: JSONObject): Map<String, String> {
    val array = answer.optJSONArray("lists") ?: return emptyMap()
    return (0 until array.length()).mapNotNull { array.optJSONObject(it) }.mapNotNull {
        val id = it.text("id") ?: return@mapNotNull null
        id to (it.text("schedulingHoursId") ?: return@mapNotNull null)
    }.toMap()
}

/** Weekly hours by id from `GET /scheduling-hours`, in this app's writing.
 * Date overrides are not kept. A set with no hours, or one unreadable, is left out. */
fun flowSavvyHours(answer: JSONObject): Map<String, String> {
    val array = answer.optJSONArray("schedulingHours") ?: return emptyMap()
    return (0 until array.length()).mapNotNull { array.optJSONObject(it) }.mapNotNull { set ->
        val id = set.text("id") ?: return@mapNotNull null
        val week = set.optJSONObject("recurringHours") ?: return@mapNotNull null
        val spec = week.keys().asSequence().flatMap { day ->
            val ranges = week.optJSONArray(day) ?: JSONArray()
            (0 until ranges.length()).asSequence().mapNotNull { ranges.optJSONObject(it) }.mapNotNull { range ->
                val from = range.text("startTime") ?: return@mapNotNull null
                val to = range.text("endTime") ?: return@mapNotNull null
                "$day $from-$to"
            }
        }.joinToString("; ")
        val windows = WeeklyWindows.read(spec) ?: return@mapNotNull null
        id to windows.text()
    }.toMap()
}

private fun JSONObject.text(name: String): String? =
    if (isNull(name)) null else optString(name).replace("\u0000", "").trim().takeIf { it.isNotEmpty() }
