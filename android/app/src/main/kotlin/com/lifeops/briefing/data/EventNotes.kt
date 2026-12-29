package com.lifeops.briefing.data

import android.content.Context
import com.lifeops.briefing.calendar.MAX_TRAVEL

/**
 * What the app knows about an event and the calendar does not: the travel time,
 * in minutes. Filed under the event's sync id, which the whole series shares,
 * or under its row until it has one. The event itself stays in the calendar.
 */
object EventNotes {
    data class Travel(val before: Int = 0, val after: Int = 0)

    private fun prefs(context: Context) = context.getSharedPreferences("event_notes", Context.MODE_PRIVATE)

    fun rowKey(row: Long) = "row:$row"

    fun syncKey(syncId: String) = "sync:$syncId"

    private fun read(text: String?): Travel? {
        val parts = text?.split(',')?.mapNotNull { it.toIntOrNull() } ?: return null
        return if (parts.size == 2) Travel(parts[0], parts[1]) else null
    }

    /** Both zero forgets the note. */
    fun setTravel(context: Context, key: String, before: Int, after: Int) {
        val travel = Travel(before.coerceIn(0, MAX_TRAVEL), after.coerceIn(0, MAX_TRAVEL))
        prefs(context).edit().apply {
            if (travel == Travel()) remove(key) else putString(key, "${travel.before},${travel.after}")
        }.apply()
    }

    /**
     * The travel filed under [key], or under [row] from before the event had a
     * sync id, which is then moved to [key].
     */
    fun travel(context: Context, key: String, row: Long): Travel {
        val prefs = prefs(context)
        read(prefs.getString(key, null))?.let { return it }
        if (key == rowKey(row)) return Travel()
        val early = read(prefs.getString(rowKey(row), null)) ?: return Travel()
        prefs.edit().remove(rowKey(row)).putString(key, "${early.before},${early.after}").apply()
        return early
    }
}
