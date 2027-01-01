package com.lifeops.briefing

import org.json.JSONException
import org.json.JSONObject

/*
 * What finished work teaches about how long a kind of task takes. Plain counting on
 * the device: every answer can be traced to the tasks it came from.
 */

/** Starts the id of work credited rather than timed; see [unbreak]. Time 0, so
 * each is a portion of its own, ahead of every timed session. */
const val CREDIT_SESSION = "done:0:"

const val DEFAULT_ESTIMATE_MILLIS = 30 * 60_000L

/** The estimate where the user gave none, as chosen in Settings. Each app sets it from
 * the stored setting before it plans. */
@Volatile
var defaultEstimateMillis = DEFAULT_ESTIMATE_MILLIS

/** Estimates proposed or fitted come in these steps, at least one each. */
private const val STEP_MINUTES = 5L

fun stepMinutes(minutes: Long): Long = maxOf(1, (minutes + STEP_MINUTES / 2) / STEP_MINUTES) * STEP_MINUTES

/**
 * [total] minutes shared in the proportions of [weights], in 5 minute steps of at least
 * 5, adding up exactly to [total] rounded to a step. With more parts than steps, each
 * gets 5 and the sum is larger.
 */
fun fitMinutes(weights: List<Long>, total: Long): List<Long> {
    if (weights.isEmpty()) return emptyList()
    val slots = maxOf(weights.size.toLong(), stepMinutes(total) / STEP_MINUTES)
    val sum = weights.sumOf { maxOf(it, 1) }.toDouble()
    val ideal = weights.map { maxOf(it, 1) * slots / sum }
    val given = ideal.map { maxOf(1L, it.toLong()) }.toMutableList()
    var over = given.sum() - slots
    while (over > 0) {
        val i = given.indices.filter { given[it] > 1 }.maxBy { given[it] - ideal[it] }
        given[i] = given[i] - 1
        over--
    }
    while (over < 0) {
        val i = given.indices.maxBy { ideal[it] - given[it] }
        given[i] = given[i] + 1
        over++
    }
    return given.map { it * STEP_MINUTES }
}

/** "3 of 5 h", "20 of 45 min". */
fun progressLabel(done: Long, total: Long): String {
    val words = durationWords(total)
    val part = durationWords(done)
    val unit = words.substringAfterLast(' ')
    val bare = part.removeSuffix(" $unit")
    return "${if (bare != part && ' ' !in bare) bare else part} of $words"
}
private const val MIN_KIND_SAMPLES = 3

/** What a task tells the learning, on the phone or the computer. */
data class PastTask(
    val title: String,
    val kind: String?,
    val estimateMillis: Long,
    val spentMillis: Long,
    val completed: Boolean,
    val spentJson: String = "{}",
    val partsJson: String = "{}",
    /** The estimate is the user's own, so it can be compared with what happened. */
    val given: Boolean = true,
    /** What else a later task like it may be offered; see [suggestDetails]. */
    val tags: List<String> = emptyList(),
    val location: String? = null,
    val hoursSpec: String? = null,
    val deadlineMillis: Long? = null,
) {
    /** Only finished work with timed sessions says how long something really takes. */
    val timed: Boolean get() = completed && logEntries(spentJson).any { !it.key.startsWith(CREDIT_SESSION) && it.value > 0 }
}

/** The portions marked done, session id to part name ("" when unnamed). */
fun partMarks(json: String?): Map<String, String> {
    if (json.isNullOrBlank()) return emptyMap()
    return try {
        val o = JSONObject(json)
        o.keys().asSequence().sorted().mapNotNull { key -> (o.opt(key) as? String)?.let { key to it } }.toMap()
    } catch (e: JSONException) {
        emptyMap()
    }
}

fun partsJson(marks: Map<String, String>): String =
    marks.toSortedMap().entries.joinToString(",", "{", "}") { "${JSONObject.quote(it.key)}:${JSONObject.quote(it.value)}" }

fun cleanPart(name: String): String = name.replace("\u0000", "").trim().take(40)

/** Longest reason kept for a proposed number. */
const val MAX_WHY = 200

/** [text] in at most [max] characters, cut between words and marked, not mid-word. */
fun clipWords(text: String, max: Int): String {
    if (text.length <= max) return text
    var head = text.take(max - 1)
    // A word ending exactly at the cut is whole.
    if (!text[max - 1].isWhitespace()) {
        val space = head.indexOfLast { it.isWhitespace() }
        if (space > 0) head = head.take(space)
    }
    if (head.lastOrNull()?.isHighSurrogate() == true) head = head.dropLast(1)
    return head.trimEnd() + "…"
}

fun cleanKind(name: String?): String? = name?.replace("\u0000", "")?.trim()?.take(40)?.takeIf { it.isNotEmpty() }

/** Session ids are "timer:<start>" or "log:<time>:<random>". */
fun sessionTime(id: String): Long = id.split(':').getOrNull(1)?.toLongOrNull() ?: 0

private val BY_TIME = compareBy<Map.Entry<String, Long>> { sessionTime(it.key) }.thenBy { it.key }

/** The session recorded last, as (id, millis). */
fun lastSession(spentJson: String): Pair<String, Long>? =
    logEntries(spentJson).entries.maxWithOrNull(BY_TIME)?.let { it.key to it.value }

/** Each named portion's time: every session since the portion before it. */
fun partDurations(spentJson: String, partsJson: String): List<Pair<String, Long>> =
    portions(spentJson, partsJson).map { it.first.lowercase() to it.second }

/** The same without credited work, which was never measured. */
private fun measuredParts(spentJson: String, partsJson: String) =
    partDurations(logJson(logEntries(spentJson).filterKeys { !it.startsWith(CREDIT_SESSION) }), partsJson)

/** The parts the user named, as typed, without the items of a breakdown. */
fun namedParts(spentJson: String, partsJson: String): List<Pair<String, Long>> =
    portions(spentJson, partsJson).filter { !it.first.startsWith("#") }

private fun portions(spentJson: String, partsJson: String): List<Pair<String, Long>> {
    val marks = partMarks(partsJson)
    var running = 0L
    return logEntries(spentJson).entries.sortedWith(BY_TIME).mapNotNull { (id, millis) ->
        running += millis
        val name = marks[id] ?: return@mapNotNull null
        val total = running
        running = 0
        if (name.isBlank() || total <= 0) null else name to total
    }
}

/** The median and the middle half. */
data class Typical(val median: Long, val low: Long, val high: Long, val count: Int)

private fun typical(samples: List<Long>): Typical? {
    if (samples.size < MIN_KIND_SAMPLES) return null
    val sorted = samples.sorted()
    val n = sorted.size
    val median = if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2
    return Typical(median, sorted[(n - 1) / 4], sorted[n - 1 - (n - 1) / 4], n)
}

internal fun sameKind(a: String?, b: String) = a?.trim().equals(b.trim(), ignoreCase = true)

fun kindTypical(kind: String, past: List<PastTask>): Typical? =
    typical(past.filter { it.timed && sameKind(it.kind, kind) }.map { it.spentMillis })

/** A part counts once it is marked, whether or not the whole task is finished. */
fun partTypicals(kind: String, past: List<PastTask>): Map<String, Typical> =
    past.filter { sameKind(it.kind, kind) }.flatMap { measuredParts(it.spentJson, it.partsJson) }
        // "#3" marks an item of a set, not a named part.
        .filter { !it.first.startsWith("#") }
        .groupBy({ it.first }, { it.second }).toSortedMap()
        .mapNotNull { (part, samples) -> typical(samples)?.let { part to it } }.toMap()

fun overallFactor(past: List<PastTask>): Double? =
    usualFactor(past.filter { it.timed && it.given }.map { it.estimateMillis to it.spentMillis })

/** To the nearest five minutes. */
private fun rounded(millis: Long): Long {
    val step = 5 * 60_000L
    return maxOf(step, (millis + step / 2) / step * step)
}

fun durationWords(millis: Long): String {
    val minutes = shownMinutes(millis)
    return when {
        minutes < 60 -> "$minutes min"
        minutes % 60 == 0L -> "${minutes / 60} h"
        else -> "${minutes / 60} h ${minutes % 60} min"
    }
}

fun Typical.label(): String = "usually ${durationWords(median)}, $count times"

/** The estimate to fill in where the user gave none. */
data class Learned(val millis: Long, val why: String?)

/** The kind's typical time; without one, the default scaled by how long work runs overall. */
fun learnedEstimate(kind: String?, past: List<PastTask>): Learned {
    cleanKind(kind)?.let { kindTypical(it, past) }?.let { return Learned(rounded(it.median), it.label()) }
    val factor = overallFactor(past)
    val why = usualLabel(factor)
    return if (factor == null || why == null) {
        Learned(defaultEstimateMillis, null)
    } else {
        Learned(rounded((defaultEstimateMillis * factor).toLong()), why)
    }
}

data class KindGuess(val kind: String, val why: String)

private val FILLER = setOf("the", "and", "for", "with", "from", "about", "new")

private fun words(text: String): Set<String> =
    Regex("\\p{L}{3,}").findAll(text.lowercase()).map { it.value }.filter { it !in FILLER }.toSet()

/** A kind named in the title, else the kind of the most similar earlier title. */
fun suggestKind(title: String, past: List<PastTask>): KindGuess? {
    val mine = words(title)
    if (mine.isEmpty()) return null
    val kinds = past.mapNotNull { cleanKind(it.kind) }.distinctBy { it.lowercase() }
    kinds.filter { words(it).let { w -> w.isNotEmpty() && mine.containsAll(w) } }.maxByOrNull { it.length }
        ?.let { return KindGuess(it, "\"$it\" is in the title") }
    return past.mapNotNull { task ->
        val kind = cleanKind(task.kind) ?: return@mapNotNull null
        val theirs = words(task.title)
        val score = (mine intersect theirs).size.toDouble() / (mine union theirs).size.coerceAtLeast(1)
        if (score < 1.0 / 3) null else Triple(score, kind, task.title)
    }.maxWithOrNull(compareBy<Triple<Double, String, String>> { it.first }.thenBy { it.third })
        ?.let { KindGuess(it.second, "like \"${it.third}\"") }
}

/** "outline usually 30 min, draft usually 1h", or null. */
fun partsLabel(kind: String?, past: List<PastTask>): String? =
    cleanKind(kind)?.let { partTypicals(it, past) }?.takeIf { it.isNotEmpty() }
        ?.entries?.joinToString(", ") { "${it.key} usually ${durationWords(it.value.median)}" }
