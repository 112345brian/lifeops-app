package com.lifeops.briefing

import android.content.Context
import android.util.Log
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.sync.EventRequest
import com.lifeops.briefing.sync.feedColumns
import org.json.JSONObject

/**
 * Does what the computer asked of the calendar, each request once. One that
 * cannot be done yet (calendar off or no permission) waits for a later sync;
 * one that never can (no such calendar, event or time) is dropped. The user
 * confirmed it on the computer.
 */
class EventInbox(private val context: Context) {
    private fun prefs() = context.getSharedPreferences("event_requests", Context.MODE_PRIVATE)

    /** True when the calendar or a note on it changed. */
    @Synchronized
    fun take(arrived: List<EventRequest>): Boolean {
        val done = prefs().getStringSet("done", emptySet()).orEmpty()
        val waiting = (prefs().getStringSet("waiting", emptySet()).orEmpty().mapNotNull(EventRequest::parse) + arrived)
            .distinctBy { it.id }.filter { it.id !in done }.sortedBy { it.at }
        if (waiting.isEmpty()) return false
        keep(done, waiting)
        if (!PhoneCalendar.canWrite(context)) return false
        var changed = false
        var finished = done
        var left = waiting
        waiting.forEach { request ->
            // Noted as done first: a crash in between loses it, and never adds it twice.
            finished = finished + request.id
            left = left.filterNot { it.id == request.id }
            keep(finished, left)
            val did = runCatching { apply(request) }
                .onFailure { Log.w("EventInbox", "could not do a calendar request", it) }.getOrDefault(false)
            if (did) changed = true
        }
        return changed
    }

    /**
     * An outside source's event: added once, then updated where the user has
     * not changed it. One the user deleted is remembered and not made again.
     */
    private fun applyKeyed(key: String, request: EventRequest): Boolean {
        val store = context.getSharedPreferences("source_events", Context.MODE_PRIVATE)
        val entry = store.getString(key, null)?.let(::JSONObject)
        fun save(row: Long, written: Map<String, String>) =
            store.edit().putString(key, JSONObject().put("row", row).put("written", JSONObject(written)).toString()).commit()
        fun gone() = store.edit().putString(key, JSONObject().put("gone", true).toString()).commit()
        if (entry?.optBoolean("gone") == true) return false
        val row = entry?.getLong("row")
        if (row != null && PhoneCalendar.read(context, row) == null) {
            gone()
            return false
        }
        if (request.remove) {
            if (row == null) return false
            PhoneCalendar.delete(context, row)
            store.edit().remove(key).commit()
            return true
        }
        val event = request.event()
        val next = PhoneCalendar.columns(event)
        if (row == null) {
            if (PhoneCalendar.counted(context).none { it.id == request.calendar && it.writable }) return false
            val made = PhoneCalendar.insert(context, request.calendar, event) ?: return false
            save(made, PhoneCalendar.read(context, made) ?: next)
            return true
        }
        val current = PhoneCalendar.read(context, row) ?: return false
        val json = entry!!.getJSONObject("written")
        val written = json.keys().asSequence().associateWith { json.getString(it) }
        val names = feedColumns(current, written, next)
        if (names.isEmpty()) return false
        PhoneCalendar.update(context, row, next, names)
        val after = PhoneCalendar.read(context, row) ?: next
        // What the user changed keeps its old record, so it stays theirs.
        save(row, written.filterKeys { it !in names } + after.filterKeys { it in names })
        return true
    }

    private fun apply(request: EventRequest): Boolean {
        request.key?.let { return applyKeyed(it, request) }
        if (request.travelOnly) {
            val event = PhoneCalendar.find(context, request.title, request.start) ?: return false
            PhoneCalendar.setTravel(context, event, request.travelBefore, request.travelAfter)
            return true
        }
        if (PhoneCalendar.counted(context).none { it.id == request.calendar && it.writable }) return false
        return PhoneCalendar.add(context, request.calendar, request.event())
    }

    private fun keep(done: Set<String>, waiting: List<EventRequest>) {
        prefs().edit().putStringSet("done", done).putStringSet("waiting", waiting.map { it.toLine() }.toSet()).commit()
    }
}
