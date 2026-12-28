package com.lifeops.briefing.sync

import com.lifeops.briefing.availability.RoutineGate
import com.lifeops.briefing.availability.WeeklyWindows
import com.lifeops.briefing.scheduling.namesSets
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.util.UUID

/*
 * A routine's window changed on the computer. Routines live on the phone, so
 * this travels as one more line among the task changes (see Asks.kt) and the
 * phone applies it. Blank [window] or [notBefore] removes it.
 */
data class RoutineEdit(
    val id: String,
    val routine: String,
    val at: Long,
    val window: String,
    val notBefore: String,
) {
    fun toLine(): String = JSONObject().put("v", "routine").put("id", id).put("t", at).put("routine", routine)
        .put("window", window).put("notBefore", notBefore).toString()

    /**
     * The routine's constraints with this edit in them. Null when nothing is to
     * change: it was applied already, the window has been changed since, or the
     * constraints cannot be read.
     */
    fun applyTo(constraintsJson: String?): String? {
        val json = if (constraintsJson.isNullOrBlank()) {
            JSONObject()
        } else {
            runCatching { JSONObject(constraintsJson) }.getOrNull() ?: return null
        }
        if (at <= json.optLong(EDITED_AT)) return null
        fun write(key: String, value: String) {
            if (value.isBlank()) json.remove(key) else json.put(key, value)
        }
        write(RoutineGate.WINDOW, window)
        write(RoutineGate.NOT_BEFORE, notBefore)
        return json.put(EDITED_AT, at).toString()
    }

    companion object {
        /** In a routine's constraints: when its window or start date last changed. */
        const val EDITED_AT = "window_edited_at"

        /** Throws [IllegalArgumentException] for a window or date that cannot be read. */
        fun new(routine: String, window: String, notBefore: String, at: Long = System.currentTimeMillis()): RoutineEdit {
            // Scheduling hours ("@a,@b") travel as they are; weekly text is checked.
            val hours = if (namesSets(window.trim())) {
                window.trim().also { spec ->
                    require(spec.split(",").all { it.startsWith("@") && it.length > 1 }) { "Not scheduling hours: $spec" }
                }
            } else {
                WeeklyWindows.parse(window.trim())?.text().orEmpty()
            }
            val date = notBefore.trim()
            val start = if (date.isEmpty()) "" else requireNotNull(RoutineGate.parseTime(date)) {
                "Not before must look like 2027-01-04 or 2027-01-04 18:00"
            }.toString()
            return RoutineEdit(UUID.randomUUID().toString(), routine, at, hours, start)
        }

        fun parse(line: String): RoutineEdit? = try {
            val o = JSONTokener(line.trim()).nextValue() as? JSONObject
            val id = o?.optString("id").orEmpty()
            val routine = o?.optString("routine").orEmpty()
            val at = o?.optLong("t") ?: 0
            if (o?.optString("v") != "routine" || id.isBlank() || id.length > 64 || routine.isBlank() || at <= 0) {
                null
            } else {
                new(routine, o.optString("window"), o.optString("notBefore"), at).copy(id = id)
            }
        } catch (e: JSONException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}
