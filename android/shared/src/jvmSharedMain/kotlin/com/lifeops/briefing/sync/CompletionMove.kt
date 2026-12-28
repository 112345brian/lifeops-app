package com.lifeops.briefing.sync

import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.movedMillis
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/*
 * A completion moved to another day on the computer. History lives on the phone,
 * so this travels like a RoutineEdit. [from] is the completion's exact time,
 * which makes applying it a second time do nothing.
 */
data class CompletionMove(val id: String, val routine: String, val at: Long, val from: Long, val to: Long) {
    fun toLine(): String = JSONObject().put("v", "moved").put("id", id).put("t", at).put("routine", routine)
        .put("from", from).put("to", to).toString()

    companion object {
        fun new(routine: String, from: Long, to: Long, at: Long = System.currentTimeMillis()) =
            CompletionMove(UUID.randomUUID().toString(), routine, at, from, to)

        fun parse(line: String): CompletionMove? = try {
            val o = JSONTokener(line.trim()).nextValue() as? JSONObject
            val move = o?.takeIf { it.optString("v") == "moved" }?.let {
                CompletionMove(it.optString("id"), it.optString("routine"), it.optLong("t"), it.optLong("from"), it.optLong("to"))
            }
            move?.takeIf { it.id.length in 1..64 && it.routine.isNotBlank() && it.at > 0 && it.from > 0 && it.to in 1..it.at }
        } catch (e: JSONException) {
            null
        }
    }
}

/** The move of [routine]'s newest completion on [from]; null when there is nothing to change. */
fun PhoneSnapshot.moveOf(
    routine: String, from: LocalDate, to: LocalDate,
    now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault(),
): CompletionMove? {
    val done = history.filter {
        it.domain == routine && Instant.ofEpochMilli(it.timestampEpochMillis).atZone(zone).toLocalDate() == from
    }.maxOfOrNull { it.timestampEpochMillis } ?: return null
    if (from == to) return null
    return CompletionMove.new(routine, done, movedMillis(done, to, now, zone), now)
}

/**
 * The snapshot as it will read once the phone has applied [moves], for those made
 * since it was written. The phone's rule answer for a moved routine is dropped,
 * as it was given for the old day.
 */
fun PhoneSnapshot.withMoves(moves: List<CompletionMove>): PhoneSnapshot {
    val events = history.toMutableList()
    val moved = mutableSetOf<String>()
    moves.filter { it.at > exportedAtEpochMillis }.sortedBy { it.at }.forEach { move ->
        val i = events.indexOfFirst { it.domain == move.routine && it.timestampEpochMillis == move.from }
        if (i < 0) return@forEach
        events[i] = events[i].copy(timestampEpochMillis = move.to)
        moved += move.routine
    }
    return if (moved.isEmpty()) this else copy(history = events, rules = rules - moved)
}
