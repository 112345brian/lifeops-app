package com.lifeops.briefing.taste

import com.lifeops.briefing.sync.SyncTask
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/*
 * What the user put ahead of what. Each choice keeps what was known of the tasks
 * then, so it outlives them. Kept with the other synced settings, as
 * "taste:c:<time>:<task>", so it travels between devices the way they do.
 */

private const val PREFIX = "taste:c:"
private const val KEPT = 200
private const val COMPARED = 5
private const val DAY = 86_400_000L

/** A task as it stood when the choice was made. No title. */
data class TaskFacts(
    val id: String, val kind: String?, val list: String?, val minutes: Long, val daysLeft: Long?, val priority: Int,
)

fun SyncTask.facts(now: Long) = TaskFacts(
    id, kind, tags.firstOrNull(), remainingDurationMillis / 60_000,
    deadlineEpochMillis?.let { Math.floorDiv(it - now, DAY) }, priority,
)

/** How the user came to it: by dragging, or by taking or refusing a proposed order. */
enum class Decided { MOVED, ACCEPTED, DENIED }

/**
 * [first] went ahead of [over] in the user's order. For [Decided.ACCEPTED] that
 * was Claude's pick; for [Decided.DENIED] Claude picked [over] and it was refused.
 * [task] is the one that moved. [noteShown]: the model that proposed it had been
 * told the profile, so its acceptance says nothing new.
 */
data class Choice(
    val at: Long, val how: Decided, val task: String, val first: List<TaskFacts>, val over: List<TaskFacts>,
    val noteShown: Boolean = false,
)

/** The choice in dragging [task] from its place in [before] to its place in [after]; null if it passed nothing. */
fun choiceFrom(how: Decided, task: String, before: List<SyncTask>, after: List<String>, now: Long): Choice? {
    val was = before.map { it.id }
    val from = was.indexOf(task)
    val to = after.indexOf(task)
    if (from < 0 || to < 0) return null
    val byId = before.associateBy { it.id }
    fun facts(ids: List<String>) = ids.mapNotNull { byId[it]?.facts(now) }
    val up = facts(was.subList(0, from).filter { after.indexOf(it) > to }.takeLast(COMPARED))
    if (up.isNotEmpty()) return Choice(now, how, task, facts(listOf(task)), up)
    val down = facts(was.subList(from + 1, was.size).filter { after.indexOf(it) in 0 until to }.take(COMPARED))
    return if (down.isEmpty()) null else Choice(now, how, task, down, facts(listOf(task)))
}

private fun TaskFacts.json() = JSONObject().put("i", id).putOpt("k", kind).putOpt("l", list).put("m", minutes)
    .putOpt("d", daysLeft).put("p", priority)

private fun facts(array: JSONArray) = (0 until array.length()).map {
    val o = array.getJSONObject(it)
    TaskFacts(
        o.getString("i"), o.optString("k").ifBlank { null }, o.optString("l").ifBlank { null }, o.getLong("m"),
        if (o.has("d")) o.getLong("d") else null, o.getInt("p"),
    )
}

/** The kept choices, oldest first. A damaged one is left out. */
fun choices(settings: Map<String, String>): List<Choice> = settings.entries
    .filter { it.key.startsWith(PREFIX) && it.value.isNotBlank() }
    .mapNotNull { (_, value) ->
        try {
            val o = JSONObject(value)
            Choice(o.getLong("at"), Decided.valueOf(o.getString("how")), o.getString("task"),
                facts(o.getJSONArray("first")), facts(o.getJSONArray("over")), o.optBoolean("note"))
        } catch (e: JSONException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }.sortedBy { it.at }

/** The settings to write to remember [made]; the oldest beyond what is kept are blanked. */
fun remembering(settings: Map<String, String>, made: List<Choice>): Map<String, String> {
    if (made.isEmpty()) return emptyMap()
    val added = made.associate { c ->
        "$PREFIX${c.at}:${c.task}" to JSONObject().put("at", c.at).put("how", c.how.name).put("task", c.task)
            .put("first", JSONArray(c.first.map { it.json() })).put("over", JSONArray(c.over.map { it.json() }))
            .put("note", c.noteShown).toString()
    }
    val old = settings.filter { it.key.startsWith(PREFIX) && it.value.isNotBlank() }.keys - added.keys
    val drop = old.sortedBy { it.removePrefix(PREFIX).substringBefore(':').toLongOrNull() ?: 0 }
        .take((old.size + added.size - KEPT).coerceAtLeast(0))
    return added + drop.associateWith { "" }
}

/** The settings to write to forget every choice. */
fun forgetting(settings: Map<String, String>): Map<String, String> =
    settings.filter { it.key.startsWith(PREFIX) && it.value.isNotBlank() }.mapValues { "" }

/** Something a task may be, with how to say that the user puts it first, or later. */
private data class Trait(val first: String, val later: String)

private val LONG = Trait("Puts long tasks first", "Puts short tasks first")
private val SOON = Trait("Puts what is due soon first", "Leaves what is due soon for later")
private val UNDATED = Trait("Puts undated tasks first", "Leaves undated tasks for later")
/** Fitted so that it is not credited to the others, but the headings already say it. */
private val PRIORITY = Trait("", "")

private fun features(t: TaskFacts): Map<Trait, Double> = buildMap {
    listOfNotNull(t.kind, t.list).map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
        .forEach { put(Trait("Puts $it first", "Leaves $it for later"), 1.0) }
    put(LONG, ln(1 + t.minutes / 30.0))
    if (t.daysLeft != null && t.daysLeft <= 2) put(SOON, 1.0)
    if (t.daysLeft == null) put(UNDATED, 1.0)
    put(PRIORITY, t.priority.toDouble())
}

/** Fewer decisions than this say nothing. */
private const val ENOUGH = 5
private const val DIFFERENT_TASKS = 3
/** How many standard deviations from no lean a trait must be. */
private const val SURE = 1.3
private const val HALF_LIFE_DAYS = 120.0
private const val UNDONE_WITHIN = 2 * 60_000L
private const val PROPOSED_WEIGHT = 0.3
private const val STEPS = 400

/** A task put ahead of another in one decision. */
private class Pairing(val choice: Choice, val first: TaskFacts, val over: TaskFacts)

/** Each pair of tasks once: the newest says how it stands, and one soon undone says nothing. */
private fun pairings(choices: List<Choice>): List<Pairing> {
    val newest = LinkedHashMap<Set<String>, Pairing>()
    choices.sortedBy { it.at }.forEach { choice ->
        // Saying nothing, it must not cancel what did say something.
        if (choice.how == Decided.ACCEPTED && choice.noteShown) return@forEach
        choice.first.forEach { a ->
            choice.over.forEach { b ->
                val key = setOf(a.id, b.id)
                val before = newest.remove(key)
                val undone = before != null && before.first.id == b.id &&
                    before.choice.how == Decided.MOVED && choice.how == Decided.MOVED &&
                    choice.at - before.choice.at <= UNDONE_WITHIN
                if (!undone) newest[key] = Pairing(choice, a, b)
            }
        }
    }
    return newest.values.toList()
}

private class Fit(
    val pairs: List<Pairing>, val columns: Map<Trait, Int>, val rows: List<Pair<Map<Int, Double>, Double>>,
    val beta: DoubleArray, /** How uncertain each weight is, one standard deviation. */ val spread: DoubleArray,
)

private fun fit(choices: List<Choice>, now: Long): Fit {
    val pairs = pairings(choices)
    val inDecision = pairs.groupingBy { it.choice.at }.eachCount()
    val columns = LinkedHashMap<Trait, Int>()
    val rows = pairs.map { pair ->
        val a = features(pair.first)
        val b = features(pair.over)
        val x = (a.keys + b.keys).associate { trait ->
            columns.getOrPut(trait) { columns.size } to (a[trait] ?: 0.0) - (b[trait] ?: 0.0)
        }.filterValues { it != 0.0 }
        val signal = if (pair.choice.how == Decided.MOVED) 1.0 else PROPOSED_WEIGHT
        val age = (now - pair.choice.at).coerceAtLeast(0) / DAY.toDouble()
        x to signal * 0.5.pow(age / HALF_LIFE_DAYS) / inDecision.getValue(pair.choice.at)
    }
    val beta = DoubleArray(columns.size)
    /** The curvature along each column, at the last step. */
    val curve = DoubleArray(columns.size)
    // The prior alone curves by one; the data by at most its weight times x squared, a quarter.
    val bound = 1 + rows.sumOf { (x, w) -> w * x.values.sumOf { it * it } } / 4
    repeat(STEPS) {
        val slope = DoubleArray(columns.size) { beta[it] }
        curve.fill(1.0)
        rows.forEach { (x, w) ->
            val p = 1 / (1 + exp(-x.entries.sumOf { beta[it.key] * it.value }))
            x.forEach { (j, v) ->
                slope[j] -= w * (1 - p) * v
                curve[j] += w * p * (1 - p) * v * v
            }
        }
        for (j in beta.indices) beta[j] -= slope[j] / minOf(bound, curve.sum())
    }
    return Fit(pairs, columns, rows, beta, spread(rows, beta))
}

/**
 * The square roots of the diagonal of the inverse Hessian. Taking the diagonal
 * before inverting overstates how sure traits that go together are.
 */
private fun spread(rows: List<Pair<Map<Int, Double>, Double>>, beta: DoubleArray): DoubleArray {
    val n = beta.size
    val h = Array(n) { i -> DoubleArray(n) { j -> if (i == j) 1.0 else 0.0 } }
    rows.forEach { (x, w) ->
        val p = 1 / (1 + exp(-x.entries.sumOf { beta[it.key] * it.value }))
        x.forEach { (i, a) -> x.forEach { (j, b) -> h[i][j] += w * p * (1 - p) * a * b } }
    }
    // Gauss-Jordan; the prior keeps every pivot at one or more, so none is swapped.
    val inverse = Array(n) { i -> DoubleArray(n) { j -> if (i == j) 1.0 else 0.0 } }
    for (c in 0 until n) {
        val pivot = h[c][c]
        for (j in 0 until n) { h[c][j] /= pivot; inverse[c][j] /= pivot }
        for (r in 0 until n) {
            val by = h[r][c]
            if (r == c || by == 0.0) continue
            for (j in 0 until n) { h[r][j] -= by * h[c][j]; inverse[r][j] -= by * inverse[c][j] }
        }
    }
    return DoubleArray(n) { sqrt(inverse[it][it]) }
}

/** The traits with more than [SURE] standard deviations of lean; for checking the sums. */
internal fun leaning(choices: List<Choice>, now: Long): Set<String> = fit(choices, now).let { f ->
    f.columns.entries.filter { it.key != PRIORITY && abs(f.beta[it.value]) > SURE * f.spread[it.value] }
        .mapTo(mutableSetOf()) { it.key.first }
}

/** The fitted weight of each trait, by how it is said of going first; for checking the sums. */
internal fun fitted(choices: List<Choice>, now: Long): Map<String, Double> =
    fit(choices, now).let { f -> f.columns.entries.associate { it.key.first to f.beta[it.value] } }

/**
 * The few things the choices show this user tends to do, strongest first: one
 * ridge logistic fit over how the two sides of every pair differ, so that traits
 * that go together share the credit. With nothing to go on every weight is nought.
 * A decision weighs as much however many tasks it moved, a proposal less than a
 * drag, and old ones fade.
 */
fun profile(choices: List<Choice>, now: Long = System.currentTimeMillis()): List<String> = fit(choices, now).run {
    columns.mapNotNull { (trait, j) ->
        if (trait == PRIORITY) return@mapNotNull null
        /** For each decision, whether the side put first had more of it. */
        val said = HashMap<Long, Double>()
        val moved = HashSet<String>()
        pairs.forEachIndexed { i, pair ->
            val difference = rows[i].first[j] ?: return@forEachIndexed
            if (trait == LONG && abs(difference) < 0.25) return@forEachIndexed
            said.merge(pair.choice.at, difference, Double::plus)
            moved += pair.choice.task
        }
        val strength = abs(beta[j]) / spread[j]
        if (said.size < ENOUGH || moved.size < DIFFERENT_TASKS || strength <= SURE) return@mapNotNull null
        val agreeing = said.values.count { if (beta[j] > 0) it > 0 else it < 0 }
        strength to "${if (beta[j] > 0) trait.first else trait.later} ($agreeing of ${said.size})"
    }.sortedByDescending { it.first }.take(5).map { it.second }
}

/** What the model is told of the profile; empty when there is nothing to say. */
fun tasteNote(settings: Map<String, String>, now: Long = System.currentTimeMillis()): String {
    val lines = profile(choices(settings), now)
    if (lines.isEmpty()) return ""
    return "\nHow this person has ordered work before (a lean, not a rule; an order they set by hand beats it):\n" +
        lines.joinToString("") { "- ${it.replace(Regex("\\s+"), " ").take(120)}\n" }
}
