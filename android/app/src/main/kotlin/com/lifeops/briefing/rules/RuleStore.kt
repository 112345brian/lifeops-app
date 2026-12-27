package com.lifeops.briefing.rules

import android.content.Context
import com.lifeops.briefing.Anchor
import com.lifeops.briefing.FlowSavvyFetchResult
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime

/** The one rule script and what running it leaves behind, on this phone only. */
class RuleStore(context: Context) {
    private val prefs = context.getSharedPreferences("rules", Context.MODE_PRIVATE)

    /** Null when there is no script, so the built-in rules apply. */
    var script: String?
        get() = prefs.getString("script", null)?.takeIf { it.isNotBlank() }
        set(value) {
            // A new script starts with a clean error.
            prefs.edit().putString("script", value).remove("error").remove("problem").commit()
        }

    /** Why the last run could not use the script. */
    var error: String?
        get() = prefs.getString("error", null)
        set(value) { prefs.edit().putString("error", value).apply() }

    /** Why an action of the last tick was not carried out. */
    var problem: String?
        get() = prefs.getString("problem", null)
        set(value) { prefs.edit().putString("problem", value).apply() }

    /** Script words for routine state as of the last tick, for the widget. */
    var labels: Map<String, String>
        get() = json("labels").let { o -> o.keys().asSequence().associateWith { o.optString(it) } }
        set(value) { prefs.edit().putString("labels", JSONObject(value).toString()).apply() }

    /** Routines that were removed, so a script naming one still runs. */
    var removed: List<RuleRoutine>
        get() {
            val all = json("removed")
            return all.keys().asSequence().toList().sorted().map { id ->
                val r = all.getJSONObject(id)
                val anchor = if (r.optBoolean("sinceLast")) Anchor.SINCE_LAST else Anchor.WINDOW
                RuleRoutine(id, r.optString("title"), r.optInt("times", 1), r.optInt("perDays", 7), anchor)
            }
        }
        set(value) {
            val all = JSONObject()
            value.forEach {
                all.put(
                    it.id,
                    JSONObject().put("title", it.title).put("times", it.times).put("perDays", it.perDays)
                        .put("sinceLast", it.anchor == Anchor.SINCE_LAST),
                )
            }
            prefs.edit().putString("removed", all.toString()).commit()
        }

    /** Which routine posted each rule notification, by notification tag. */
    var notified: Map<String, String>
        get() = json("notified").let { o -> o.keys().asSequence().associateWith { o.optString(it) } }
        set(value) { prefs.edit().putString("notified", JSONObject(value).toString()).apply() }

    var state: JSONObject
        get() = json("state")
        set(value) { prefs.edit().putString("state", value.toString()).commit() }

    /** Keys of actions already carried out, oldest first. */
    var ran: List<String>
        get() {
            val array = runCatching { JSONArray(prefs.getString("ran", "[]")) }.getOrDefault(JSONArray())
            return (0 until array.length()).map { array.getString(it) }
        }
        set(value) { prefs.edit().putString("ran", JSONArray(value).toString()).commit() }

    /** Calendar events and FlowSavvy tasks as of the last tick that reached FlowSavvy. */
    val fetched: JSONObject get() = json("fetched")

    fun saveFetched(result: FlowSavvyFetchResult, now: LocalDateTime) {
        val events = result.scheduleItems.filter { it.itemType == "event" }.mapNotNull { item ->
            val start = item.startTime ?: return@mapNotNull null
            JSONObject().put("date", start.take(10)).put("start", start).put("title", item.title.orEmpty())
                .put("allDay", item.allDay)
        }
        val tasks = result.incompleteTasks.map {
            JSONObject().put("id", it.id).put("title", it.title.orEmpty()).put("due", it.dueDateTime?.take(10))
                .put("minutes", it.durationMinutes).put("done", it.completed).put("local", false)
        }
        val json = JSONObject().put("at", now.toString()).put("events", JSONArray(events)).put("tasks", JSONArray(tasks))
        prefs.edit().putString("fetched", json.toString()).apply()
    }

    private fun json(key: String): JSONObject =
        runCatching { JSONObject(prefs.getString(key, null) ?: "{}") }.getOrDefault(JSONObject())
}
