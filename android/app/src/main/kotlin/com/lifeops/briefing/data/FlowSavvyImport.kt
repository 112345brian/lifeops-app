package com.lifeops.briefing.data

import androidx.room.withTransaction
import com.lifeops.briefing.FlowSavvyClient
import com.lifeops.briefing.flowSavvyPriority
import com.lifeops.briefing.cleanBuffer
import com.lifeops.briefing.cleanColour
import com.lifeops.briefing.cleanLocation
import com.lifeops.briefing.plainNotes
import com.lifeops.briefing.availability.WeeklyWindows
import org.json.JSONArray
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONObject

private const val DEFAULT_TASK_MINUTES = 30

data class FlowSavvyImportResult(val added: Int, val finished: Int)

/** Copies FlowSavvy tasks onto the phone. It only reads. Running it again adds nothing
 * that is already here and never changes local edits; a copy whose original was since
 * finished in FlowSavvy is marked done once. */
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
    val open = items(false)
    val done = items(true).mapNotNull { it.text("id") }.toSet()
    fun millis(value: String?): Long? = value?.let {
        runCatching { LocalDateTime.parse(it) }.recoverCatching { _ -> LocalDate.parse(it).atTime(23, 59) }.getOrNull()
            ?.atZone(zone)?.toInstant()?.toEpochMilli()
    }
    return db.withTransaction {
        val dao = db.ownedTaskDao()
        var finished = 0
        val here = dao.getAll()
        for (task in here) {
            if (task.sourceProvider != FLOWSAVVY_SOURCE || task.completed || task.sourceId !in done) continue
            val source = runCatching { JSONObject(task.sourceJson.orEmpty()) }.getOrDefault(JSONObject())
            if (source.optBoolean("remoteDone")) continue
            dao.update(task.copy(completed = true, sourceJson = source.put("remoteDone", true).toString()))
            finished++
        }
        val known = supersededRemoteIds(here)
        val fresh = open.distinctBy { it.text("id") }.mapNotNull { item ->
            val id = item.text("id") ?: return@mapNotNull null
            val title = item.text("title") ?: return@mapNotNull null
            if (id in known || id in done || item.optBoolean("completed")) return@mapNotNull null
            val minutes = item.optInt("durationMinutes", 0).takeIf { it > 0 } ?: DEFAULT_TASK_MINUTES
            val block = item.optInt("minLengthMinutes", 0)
            OwnedTaskEntity(
                notes = plainNotes(item.text("notes")),
                location = cleanLocation(item.text("location")),
                colour = cleanColour(item.text("customColor")),
                bufferBeforeMinutes = cleanBuffer(item.optInt("bufferBeforeMinutes", 0)),
                bufferAfterMinutes = cleanBuffer(item.optInt("bufferAfterMinutes", 0)),
                priority = flowSavvyPriority(item.text("priority")),
                minimumBlockMillis = (if (block > 0) minOf(block, minutes) else 15) * 60_000L,
                wholeBlock = block >= minutes,
                listName = item.text("listId")?.let(listNames::get),
                hoursSpec = (item.text("schedulingHoursId") ?: item.text("listId")?.let(listHours::get))
                    ?.let(hoursById::get),
                id = "$FLOWSAVVY_SOURCE:$id", title = title,
                estimatedDurationMillis = minutes * 60_000L,
                completedDurationMillis = item.optInt("progressMinutes", 0).coerceIn(0, minutes - 1) * 60_000L,
                earliestStartEpochMillis = millis(item.text("canBeStartedAt")) ?: now,
                deadlineEpochMillis = millis(item.text("dueDateTime")),
                sourceProvider = FLOWSAVVY_SOURCE, sourceId = id, sourceJson = item.toString(),
            )
        }
        FlowSavvyImportResult(added = dao.insertIfAbsent(fresh).count { it != -1L }, finished = finished)
    }
}

fun flowSavvyList(client: FlowSavvyClient): (Boolean) -> JSONObject =
    { completed -> client.listItems(mapOf("itemType" to "task", "completed" to completed)) }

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
