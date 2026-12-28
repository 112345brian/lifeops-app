package com.lifeops.briefing

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId

/** The last FlowSavvy fetch that worked, kept for ticks that cannot reach it. */
internal object FlowSavvyCache {
    class Stored(val result: FlowSavvyFetchResult, val at: Long)

    private fun prefs(context: Context) = context.getSharedPreferences("lifeops_flowsavvy_cache", Context.MODE_PRIVATE)

    fun save(context: Context, result: FlowSavvyFetchResult, now: LocalDateTime) {
        val items = result.scheduleItems.map {
            JSONObject().put("itemId", it.itemId).put("itemType", it.itemType).put("title", it.title)
                .put("startTime", it.startTime).put("allDay", it.allDay).put("completed", it.completed)
                .put("thisPartCompleted", it.thisPartCompleted).put("endTime", it.endTime)
        }
        val tasks = result.incompleteTasks.map {
            JSONObject().put("id", it.id).put("title", it.title).put("due", it.dueDateTime)
                .put("minutes", it.durationMinutes).put("progress", it.progressMinutes).put("completed", it.completed)
                .put("earliest", it.earliestDateTime).put("priority", it.priority).put("hours", it.hours)
                .put("list", it.list).put("buffer", it.bufferMinutes).put("after", JSONArray(it.after))
        }
        val all = JSONObject().put("at", now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
            .put("items", JSONArray(items)).put("tasks", JSONArray(tasks))
        prefs(context).edit().putString("fetch", all.toString()).apply()
    }

    /** Null before the first good fetch, or when what is stored cannot be read. */
    fun load(context: Context): Stored? = runCatching {
        val all = JSONObject(prefs(context).getString("fetch", null) ?: return null)
        fun JSONObject.text(name: String) = if (isNull(name)) null else getString(name)
        fun JSONObject.number(name: String) = if (isNull(name)) null else getInt(name)
        fun <T> JSONArray.map(read: (JSONObject) -> T) = (0 until length()).map { read(getJSONObject(it)) }
        val items = all.getJSONArray("items").map {
            RawScheduleItem(it.text("itemId"), it.text("itemType"), it.text("title"), it.text("startTime"),
                it.getBoolean("allDay"), it.getBoolean("completed"), it.getBoolean("thisPartCompleted"), it.text("endTime"))
        }
        val tasks = all.getJSONArray("tasks").map { task ->
            val after = task.getJSONArray("after")
            RawTaskItem(task.text("id"), task.text("title"), task.text("due"), task.number("minutes"),
                task.number("progress"), task.getBoolean("completed"), task.text("earliest"), task.getInt("priority"),
                task.text("hours"), task.text("list"), task.getInt("buffer"),
                (0 until after.length()).map { after.getString(it) })
        }
        Stored(FlowSavvyFetchResult(items, tasks), all.getLong("at"))
    }.getOrNull()
}
