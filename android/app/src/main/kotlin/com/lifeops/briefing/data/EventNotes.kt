package com.lifeops.briefing.data

import android.content.Context
import com.lifeops.briefing.calendar.MAX_TRAVEL
import com.lifeops.briefing.tags.cleanTags
import com.lifeops.briefing.tags.decodeTags
import com.lifeops.briefing.tags.encodeTags

/**
 * What the app knows about an event and the calendar does not: the travel time,
 * in minutes, and its tags. Filed under the event's sync id, which the whole series shares,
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

    private const val TAGS = "tags|"

    /** None forgets the note. */
    fun setTags(context: Context, key: String, tags: List<String>) {
        prefs(context).edit().apply {
            val text = encodeTags(cleanTags(tags))
            if (text == null) remove(TAGS + key) else putString(TAGS + key, text)
        }.apply()
    }

    /** As [travel]: a note from before the sync id moves to [key]. */
    fun tags(context: Context, key: String, row: Long): List<String> {
        val prefs = prefs(context)
        prefs.getString(TAGS + key, null)?.let { return decodeTags(it) }
        if (key == rowKey(row)) return emptyList()
        val early = prefs.getString(TAGS + rowKey(row), null) ?: return emptyList()
        prefs.edit().remove(TAGS + rowKey(row)).putString(TAGS + key, early).apply()
        return decodeTags(early)
    }

    /** Renames [tag] on every event; null takes it off. */
    fun retag(context: Context, tag: String, to: String?) {
        val prefs = prefs(context)
        val edit = prefs.edit()
        prefs.all.forEach { (key, value) ->
            if (!key.startsWith(TAGS)) return@forEach
            val tags = decodeTags(value as? String)
            if (tag !in tags) return@forEach
            val next = encodeTags(tags.mapNotNull { if (it == tag) to else it }.distinct())
            if (next == null) edit.remove(key) else edit.putString(key, next)
        }
        edit.apply()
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
