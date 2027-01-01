package com.lifeops.briefing.sync

import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.data.SnapshotRoutine
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.util.UUID

/*
 * A routine added or changed on the computer. Routines live on the phone, so
 * this travels like a RoutineEdit and the phone applies it. Windows and start
 * dates stay with RoutineEdit.
 */

/** What the computer's routine form holds. */
data class RoutineShape(
    val title: String,
    val times: Int,
    val perDays: Int,
    /** "window" or "since_last". */
    val anchor: String,
    /** "notify" or "schedule_task". */
    val onDue: String,
) {
    private fun cleaned() = copy(title = title.filterNot { it.isISOControl() }.trim())

    val valid: Boolean
        get() = cleaned().title.length in 1..200 && times in 1..999 && perDays in 1..3650 &&
            anchor in listOf("window", "since_last") && onDue in listOf("notify", "schedule_task")

    internal fun toJson() = JSONObject().put("title", title).put("times", times).put("perDays", perDays)
        .put("anchor", anchor).put("onDue", onDue)

    internal companion object {
        fun read(o: JSONObject) = RoutineShape(o.optString("title"), o.optInt("times"), o.optInt("perDays"),
            o.optString("anchor"), o.optString("onDue"))
    }

    /** Ready to be sent. Throws [IllegalArgumentException] for one that cannot be. */
    fun checked(): RoutineShape {
        require(valid) { "Needs a title, and times and days of 1 or more" }
        return cleaned()
    }
}

data class RoutineDef(
    val id: String,
    val routine: String,
    val at: Long,
    /**
     * What the routine was when it was changed here; null for a new one. The
     * phone applies the change only while the routine still is that, so a later
     * change made on the phone is never written over.
     */
    val was: RoutineShape?,
    val shape: RoutineShape,
) {
    fun toLine(): String = JSONObject().put("v", "routinedef").put("id", id).put("t", at).put("routine", routine)
        .put("shape", shape.toJson()).putOpt("was", was?.toJson()).toString()

    companion object {
        fun new(routine: String, was: RoutineShape?, shape: RoutineShape, at: Long = System.currentTimeMillis()) =
            RoutineDef(UUID.randomUUID().toString(), routine, at, was, shape.checked())

        fun parse(line: String): RoutineDef? = try {
            val o = JSONTokener(line.trim()).nextValue() as? JSONObject
            val id = o?.optString("id").orEmpty()
            val routine = o?.optString("routine").orEmpty()
            val at = o?.optLong("t") ?: 0
            val shape = o?.optJSONObject("shape")?.let(RoutineShape::read)
            if (o?.optString("v") != "routinedef" || id.isBlank() || id.length > 64 || routine.isBlank() ||
                routine.length > 200 || at <= 0 || shape == null || !shape.valid
            ) {
                null
            } else {
                // Not checked: it is only compared with what the phone holds.
                RoutineDef(id, routine, at, o.optJSONObject("was")?.let(RoutineShape::read), shape.checked())
            }
        } catch (e: JSONException) {
            null
        }
    }
}

/**
 * An id for a routine made here. The end is random: the computer does not know
 * which ids the phone has already used.
 */
fun newRoutineId(title: String, random: String = UUID.randomUUID().toString().take(6)): String {
    val words = title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).trim('-')
    return words.ifEmpty { "routine" } + "-" + random
}

fun SnapshotRoutine.shape() = RoutineShape(title, timesPerWindow, perDays, anchor, onDue)

/** The snapshot as it will be once the phone has applied what is still on its way. */
fun PhoneSnapshot.withRoutineDefs(defs: List<RoutineDef>): PhoneSnapshot {
    val waiting = defs.filter { it.at > exportedAtEpochMillis }.sortedBy { it.at }
    if (waiting.isEmpty()) return this
    val all = routines.associateByTo(LinkedHashMap()) { it.id }
    waiting.forEach { def ->
        val old = all[def.routine] ?: if (def.was == null) {
            SnapshotRoutine(def.routine, "", 1, 7, "window")
        } else {
            return@forEach
        }
        val s = def.shape
        all[def.routine] = old.copy(title = s.title, timesPerWindow = s.times, perDays = s.perDays,
            anchor = s.anchor, onDue = s.onDue)
    }
    return copy(routines = all.values.toList())
}
