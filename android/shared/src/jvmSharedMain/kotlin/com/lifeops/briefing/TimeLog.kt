package com.lifeops.briefing

import org.json.JSONException
import org.json.JSONObject
import kotlin.math.roundToInt

/*
 * Real time spent on a task. Each session is its own entry, {"<id>": millis}, and
 * entries are only ever added, so two devices logging the same task add up.
 * Nothing here is capped at the estimate.
 */

/** One session cannot be longer than this; a timer left running for days is a mistake. */
const val MAX_LOG_MILLIS = 24 * 60 * 60_000L
private const val MAX_TOTAL_MILLIS = 100_000_000_000_000L

fun logEntries(json: String?): Map<String, Long> {
    if (json.isNullOrBlank()) return emptyMap()
    return try {
        val o = JSONObject(json)
        o.keys().asSequence().sorted().mapNotNull { key ->
            val millis = (o.opt(key) as? Number)?.toLong()
            if (millis == null || millis !in 0..MAX_LOG_MILLIS) null else key to millis
        }.toMap()
    } catch (e: JSONException) {
        emptyMap()
    }
}

/** Keys in order, so equal logs are equal text. */
fun logJson(entries: Map<String, Long>): String =
    entries.toSortedMap().entries.joinToString(",", "{", "}") { "${JSONObject.quote(it.key)}:${it.value}" }

/** An [id] already there is left alone, so recording the same session twice counts once. */
fun addLogEntry(json: String, id: String, millis: Long): String {
    require(millis > 0) { "Progress must be positive" }
    val entries = logEntries(json)
    return if (id in entries) json else logJson(entries + (id to minOf(millis, MAX_LOG_MILLIS)))
}

/** [base] (what was recorded before sessions were kept) plus every session. */
fun spentMillis(base: Long, json: String?): Long = logEntries(json).values.fold(base) { sum, millis ->
    minOf(sum + millis, MAX_TOTAL_MILLIS)
}

/**
 * [entries] and [base] changed so that they add up to [target]: time added is a
 * session of its own, [id]; time taken back comes off the newest sessions first.
 */
fun spentAs(base: Long, json: String, target: Long, id: String): Pair<Long, String> {
    val spent = spentMillis(base, json)
    val wanted = target.coerceIn(0, MAX_TOTAL_MILLIS)
    if (wanted > spent) return base to addLogEntry(json, id, wanted - spent)
    val entries = logEntries(json).toMutableMap()
    var over = spent - wanted
    // Ids carry when they were made, after the first colon.
    entries.keys.sortedByDescending { it.substringAfter(':') }.forEach { key ->
        val taken = minOf(over, entries.getValue(key))
        entries[key] = entries.getValue(key) - taken
        over -= taken
    }
    return (base - over).coerceAtLeast(0) to logJson(entries)
}

/** What work that should have been finished is still given: a quarter of [estimate],
 * at least one [block], never more than the whole. */
fun reserveMillis(estimate: Long, block: Long): Long = minOf(estimate, maxOf(block, estimate / 4))

/** Never negative. An open task that has run past its estimate keeps [reserveMillis],
 * since how much more is unknown. */
fun remainingMillis(estimate: Long, spent: Long, block: Long, completed: Boolean): Long = when {
    completed -> 0
    spent < estimate -> estimate - spent
    else -> reserveMillis(estimate, block)
}

/** Whole minutes as shown, to the nearest. */
fun shownMinutes(millis: Long): Long = (millis + 30_000) / 60_000

/** "25 min left", or "Over by 10 min, 30 min left" once the estimate has passed.
 * The figures agree with the time spent shown beside them. */
fun leftLabel(estimate: Long, spent: Long, remaining: Long): String {
    fun words(minutes: Long) = durationWords(minutes * 60_000)
    val over = shownMinutes(spent) - shownMinutes(estimate)
    val left = if (remaining == estimate - spent) -over else shownMinutes(remaining)
    return (if (over > 0) "Over by ${words(over)}, " else "") + "${words(left)} left"
}

private const val MIN_SAMPLES = 5

/**
 * How long finished work really took against its estimate (the median), from
 * (estimate, spent) pairs. Null with too few to say.
 */
fun usualFactor(samples: List<Pair<Long, Long>>): Double? {
    val ratios = samples.filter { it.first > 0 && it.second > 0 }.map { it.second.toDouble() / it.first }.sorted()
    if (ratios.size < MIN_SAMPLES) return null
    val middle = ratios.size / 2
    return if (ratios.size % 2 == 1) ratios[middle] else (ratios[middle - 1] + ratios[middle]) / 2
}

/** "usually 1.4x", or null when there is nothing worth saying. It only informs. */
fun usualLabel(factor: Double?): String? {
    val tenths = factor?.let { (it * 10).roundToInt() } ?: return null
    return if (tenths == 10 || tenths == 0) null else "usually ${tenths / 10}.${tenths % 10}x"
}
