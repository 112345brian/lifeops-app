package com.lifeops.briefing.data

import androidx.room.withTransaction
import com.lifeops.briefing.FlowSavvyClient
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
            OwnedTaskEntity(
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

private fun JSONObject.text(name: String): String? =
    if (isNull(name)) null else optString(name).replace("\u0000", "").trim().takeIf { it.isNotEmpty() }
