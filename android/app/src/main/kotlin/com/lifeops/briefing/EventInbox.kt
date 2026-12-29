package com.lifeops.briefing

import android.content.Context
import android.util.Log
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.sync.EventRequest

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

    private fun apply(request: EventRequest): Boolean {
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
