package com.lifeops.briefing

import com.lifeops.briefing.sync.SyncTask
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/*
 * How long what is left will take. A task is plain, a list of steps, or a set of
 * similar items. Times run long and are skewed, so everything is averaged in log
 * time, and a few observations are pulled toward the level above:
 * (n * mean + k * parent) / (n + k).
 *
 * Three layers per task and item: the app's suggestion, Claude's revision, and the
 * user's own number, which always wins.
 */

const val STEPS = "steps"
const val UNITS = "units"

private const val K = 3.0
/** 80th percentile of a normal distribution; planning uses this, not the middle. */
private const val Z = 0.8416
private const val PRIOR_VARIANCE = 0.25
private const val UNIT_PRIOR = 10 * 60_000L
private const val STEP_PRIOR = 30 * 60_000L
const val MAX_ITEMS = 200

/** A removed item that only remembers, for [unbreak], what the task was before:
 * "user" its given estimate (0 for none), "order" which breakdown this is. */
private const val WAS = "_was"

/**
 * A step or one item of a set. Every property ever set stays in [SyncTask.itemsJson],
 * zero or blank meaning none, so that taking a value back reaches other devices.
 */
data class Item(
    val id: String,
    val name: String = "",
    val order: Int = 0,
    val done: Boolean? = null,
    /** The user's own number, 0 for none. */
    val userMillis: Long = 0,
    /** Claude's number, 0 for none. */
    val claudeMillis: Long = 0,
    /** Claude's relative effort in percent, 100 an ordinary item; 0 unrated. */
    val effort: Int = 0,
    val why: String = "",
    val gone: Boolean = false,
)

fun itemMap(json: String?): Map<String, Map<String, Any>> {
    if (json.isNullOrBlank()) return emptyMap()
    return try {
        val o = JSONObject(json)
        o.keys().asSequence().sorted().mapNotNull { id ->
            val props = o.optJSONObject(id) ?: return@mapNotNull null
            id to props.keys().asSequence().sorted().associateWith { props.get(it) }
        }.toMap()
    } catch (e: JSONException) {
        emptyMap()
    }
}

fun itemsJson(items: Map<String, Map<String, Any>>): String =
    items.toSortedMap().entries.joinToString(",", "{", "}") { (id, props) ->
        JSONObject.quote(id) + ":" + props.toSortedMap().entries.joinToString(",", "{", "}") { (k, v) ->
            JSONObject.quote(k) + ":" + if (v is String) JSONObject.quote(v) else v.toString()
        }
    }

/** The items that exist, in order. */
fun items(task: SyncTask): List<Item> = itemMap(task.itemsJson).map { (id, p) ->
    fun number(name: String) = (p[name] as? Number)?.toLong() ?: 0
    Item(
        id, p["name"] as? String ?: "", number("order").toInt(), p["done"] as? Boolean, number("user"),
        number("claude"), number("effort").toInt(), p["why"] as? String ?: "", p["gone"] as? Boolean ?: false,
    )
}.filter { !it.gone }.sortedWith(compareBy<Item> { it.order }.thenBy { it.id })

/** Sets properties on one item, keeping the rest. */
fun SyncTask.withItem(id: String, vararg props: Pair<String, Any>): SyncTask {
    val all = itemMap(itemsJson)
    return copy(itemsJson = itemsJson(all + (id to (all[id].orEmpty() + props))))
}

private fun marked(task: SyncTask): Map<String, Long> =
    partDurations(task.spentJson, task.partsJson).filter { it.first.startsWith("#") }
        .groupBy({ it.first.drop(1) }, { it.second }).mapValues { it.value.sum() }

/** Marked done by hand, or else by finishing a session on it. */
fun isDone(item: Item, task: SyncTask): Boolean =
    item.done ?: partMarks(task.partsJson).values.any { it.equals("#${item.id}", ignoreCase = true) }

fun itemLabel(shape: String?, item: Item): String = item.name.ifBlank { if (shape == UNITS) "Item ${item.id}" else "Step" }

/** Turns [task] into a set of [count] similar items; items already there are kept. */
fun asUnits(task: SyncTask, count: Int): SyncTask {
    require(count in 1..MAX_ITEMS) { "Count must be 1 to $MAX_ITEMS" }
    var out = closePlainTime(task).copy(shape = UNITS)
    val there = itemMap(task.itemsJson)
    there.keys.filter { (it.toIntOrNull() ?: Int.MAX_VALUE) > count }.forEach { out = out.withItem(it, "gone" to true) }
    (1..count).forEach { n -> out = out.withItem("$n", "order" to n, "gone" to false) }
    return out.remembering(task)
}

/** Notes what [before] was, when this breaks a plain task down. */
private fun SyncTask.remembering(before: SyncTask): SyncTask {
    if (before.shape != null) return this
    val count = (itemMap(before.itemsJson)[WAS]?.get("order") as? Number)?.toInt() ?: 0
    return withItem(
        WAS, "gone" to true, "order" to count + 1,
        "user" to if (before.estimateGuessed) 0L else before.estimatedDurationMillis,
    )
}

/**
 * [task] as the one plain task it was, however many of its steps or items are done.
 * The time of finished ones stays as work done, under their names; the rest goes.
 * [plan] is the task's own, for what a ticked but untimed one was worth. A
 * breakdown older than the note of the estimate takes [recovered], or keeps the
 * total. Removed items stay marked gone, so that other devices drop them too.
 */
fun unbreak(task: SyncTask, plan: Plan, recovered: Long? = null): SyncTask {
    if (task.shape == null) return task
    val all = itemMap(task.itemsJson)
    val was = all[WAS]
    val generation = (was?.get("order") as? Number)?.toInt() ?: 0
    val times = marked(task)
    val names = items(task).associate { item ->
        item.id.lowercase() to cleanPart(itemLabel(task.shape, item).trimStart('#'))
    }
    val marks = partMarks(task.partsJson).mapValues { (_, part) ->
        if (part.startsWith("#")) names[part.drop(1).lowercase()].orEmpty() else part
    }.toMutableMap()
    var spent = task.spentJson
    plan.items.filter { it.done && (times[it.item.id.lowercase()] ?: 0) <= 0 }.forEach { row ->
        val entry = "$CREDIT_SESSION$generation-${row.item.id}"
        // The figure it was given, else the middle of what the app expected.
        val worth = row.item.userMillis.takeIf { it > 0 } ?: row.item.claudeMillis.takeIf { it > 0 } ?: row.estimate.typical
        spent = addLogEntry(spent, entry, worth.coerceIn(1, MAX_LOG_MILLIS))
        marks[entry] = names[row.item.id.lowercase()].orEmpty()
    }
    var out = task.copy(shape = null, spentJson = spent, partsJson = partsJson(marks))
    all.keys.filter { it != WAS }.forEach {
        out = out.withItem(it, "gone" to true, "done" to false, "name" to "", "user" to 0L, "claude" to 0L,
            "effort" to 0, "why" to "")
    }
    if (task.estimateGuessed) return out
    val given = (was?.get("user") as? Number)?.toLong()?.takeIf { it > 0 } ?: recovered
    return given?.let { out.copy(estimatedDurationMillis = it) } ?: out
}

/** Ticked items with no timed session: work done that the log does not hold. */
private fun tickedMillis(task: SyncTask): Long {
    val times = marked(task)
    return items(task).filter { isDone(it, task) && (times[it.id.lowercase()] ?: 0) <= 0 }
        .sumOf { it.userMillis.takeIf { m -> m > 0 } ?: it.claudeMillis }
}

/** Time the finished items took: timed where it was, else their figure. */
internal fun doneItemsMillis(task: SyncTask): Long {
    val times = marked(task)
    val done = items(task).filter { isDone(it, task) }.map { it.id.lowercase() }.toSet()
    return tickedMillis(task) + times.filterKeys { it in done }.values.sum()
}

/** The total the user gave or accepted, which [unbreak] returns to; the estimate
 * of a broken down task itself follows what is left. */
fun acceptedTotal(task: SyncTask): Long =
    (itemMap(task.itemsJson)[WAS]?.get("user") as? Number)?.toLong()?.takeIf { it > 0 && task.shape != null }
        ?: task.estimatedDurationMillis

internal fun SyncTask.accepting(total: Long): SyncTask =
    copy(estimatedDurationMillis = total, estimateGuessed = false).let {
        if (it.shape == null) it else it.withItem(WAS, "gone" to true, "user" to total)
    }

/** A total set by hand. The open items of a breakdown share what the finished ones
 * leave of it, in the proportions they had. */
fun withTotal(task: SyncTask, millis: Long, plan: Plan): SyncTask {
    if (task.shape == null) return task.accepting(millis)
    val open = plan.items.filter { !it.done }
    if (open.isEmpty()) return task.accepting(millis)
    val done = doneItemsMillis(task)
    val minutes = fitMinutes(open.map { it.estimate.typical / 60_000 }, (millis - done) / 60_000)
    var out = task
    open.zip(minutes).forEach { (row, m) -> out = out.withItem(row.item.id, "user" to m * 60_000) }
    return out.accepting(maxOf(millis, done + minutes.sum() * 60_000))
}

/** Work done and the total it is part of. */
fun progressOf(task: SyncTask): Pair<Long, Long> =
    (task.spentDurationMillis + tickedMillis(task)) to acceptedTotal(task)

/** Ends an unnamed portion at the last session of a plain task, so that the first
 * item finished is not recorded as having taken all the time spent before. */
private fun closePlainTime(task: SyncTask): SyncTask {
    if (task.shape != null) return task
    val last = lastSession(task.spentJson)?.first ?: return task
    val marks = partMarks(task.partsJson)
    return if (last in marks) task else task.copy(partsJson = partsJson(marks + (last to "")))
}

data class NewStep(val name: String, val minutes: Long = 0, val why: String = "")

/** "outline 30" on each line: a name, then optionally minutes. */
fun parseSteps(text: String): List<NewStep> = text.lines().mapNotNull { line ->
    val trimmed = line.trim()
    val minutes = trimmed.substringAfterLast(' ', "").toLongOrNull()?.takeIf { it in 1..100_000 }
    val name = if (minutes == null) trimmed else trimmed.substringBeforeLast(' ').trim()
    name.takeIf { it.isNotEmpty() }?.let { NewStep(it, minutes ?: 0) }
}

/** Replaces the steps. One with the same name keeps its time and state. [byClaude]
 * says whose numbers [steps] carry. */
fun asSteps(task: SyncTask, steps: List<NewStep>, byClaude: Boolean): SyncTask {
    require(steps.size in 1..MAX_ITEMS) { "Give 1 to $MAX_ITEMS steps" }
    val old = if (task.shape == STEPS) items(task).toMutableList() else mutableListOf()
    var out = closePlainTime(task).copy(shape = STEPS)
    val kept = mutableSetOf<String>()
    steps.forEachIndexed { index, step ->
        val name = cleanPart(step.name)
        require(name.isNotEmpty()) { "A step needs a name" }
        val id = old.firstOrNull { it.name.equals(name, ignoreCase = true) }?.also { old.remove(it) }?.id
            ?: UUID.randomUUID().toString().take(8)
        kept += id
        out = out.withItem(id, "name" to name, "order" to index + 1, "gone" to false)
        val millis = step.minutes * 60_000
        if (byClaude) {
            out = out.withItem(id, "claude" to millis, "why" to clipWords(step.why, MAX_WHY))
        } else if (millis > 0) {
            out = out.withItem(id, "user" to millis)
        }
    }
    itemMap(out.itemsJson).keys.filter { it !in kept && it != WAS }.forEach { out = out.withItem(it, "gone" to true) }
    return out.remembering(task)
}

/** The same work again: nothing done, and no judgement about the old sheet. */
fun freshItems(json: String): String = itemsJson(
    itemMap(json).mapValues { (_, props) ->
        props.mapValues { (name, value) ->
            when (name) {
                "done" -> false
                "claude", "effort" -> 0
                "why" -> ""
                else -> value
            }
        }
    },
)

/** Back to what the app suggests. */
fun useSuggestion(task: SyncTask): SyncTask = task.copy(
    estimateGuessed = true, claudeMillis = 0, claudeWhy = null,
    // A title that says how long is otherwise left at the figure it has.
    estimatedDurationMillis = DurationHistory(emptyList()).guess(task.title)?.millis ?: task.estimatedDurationMillis,
)

enum class Source(val label: String) { APP("suggested"), CLAUDE("Claude"), YOURS("yours") }

/** [typical] is the middle outcome, [upper] the one planned for. */
data class Estimate(val typical: Long, val upper: Long, val source: Source, val why: String? = null)

data class ItemPlan(val item: Item, val done: Boolean, val estimate: Estimate)

/** [totalMillis] is what the task's estimate should say: spent plus the cautious rest. */
data class Plan(val estimate: Estimate, val items: List<ItemPlan>, val totalMillis: Long)

private data class Level(val mean: Double, val variance: Double, val n: Int)

/** [samples] in log time, pulled toward [parent]. */
private fun pool(samples: List<Double>, parent: Level): Level {
    if (samples.isEmpty()) return parent.copy(n = 0)
    val n = samples.size
    val own = samples.average()
    val mean = (n * own + K * parent.mean) / (n + K)
    val variance = (samples.sumOf { (it - own) * (it - own) } + K * parent.variance) / (n + K)
    return Level(mean, variance, n)
}

private fun ordinary(effort: Int) = if (effort <= 0) 1.0 else effort / 100.0

/** How much the learning knows; built once from every task. */
class Learning(tasks: List<SyncTask>) {
    private val all = tasks.sortedBy { it.id }
    private val past = all.map { it.toPastTask() }
    private val history = DurationHistory(past)

    private class Timed(val task: SyncTask, val item: Item, val millis: Long)

    private val timedItems: List<Timed> = all.flatMap { task ->
        val times = marked(task)
        items(task).mapNotNull { item -> times[item.id.lowercase()]?.takeIf { it > 0 }?.let { Timed(task, item, it) } }
    }

    /** How many times longer twice Claude's effort really takes: 1 when ratings are
     * right, learned within each set so its own pace does not count. */
    fun effortWeight(kind: String?): Double {
        var xy = 0.0
        var xx = 0.0
        timedItems.filter { it.task.shape == UNITS && sameKind(it.task, kind) }.groupBy { it.task.id }.values.forEach { set ->
            val x = set.map { ln(ordinary(it.item.effort)) }
            val y = set.map { ln(it.millis.toDouble()) }
            val mx = x.average()
            val my = y.average()
            x.indices.forEach {
                xy += (x[it] - mx) * (y[it] - my)
                xx += (x[it] - mx) * (x[it] - mx)
            }
        }
        return ((xy + 0.5) / (xx + 0.5)).coerceIn(0.0, 3.0)
    }

    /** Actual over Claude's minutes, for this kind: above 1 when Claude runs optimistic. */
    fun claudeBias(kind: String?): Double {
        val ratios = timedItems.filter { it.item.claudeMillis > 0 && sameKind(it.task, kind) }
            .map { ln(it.millis.toDouble() / it.item.claudeMillis) } +
            all.filter { it.shape == null && it.claudeMillis > 0 && it.toPastTask().timed && sameKind(it, kind) }
                .map { ln(it.spentDurationMillis.toDouble() / it.claudeMillis) }
        return exp(ratios.sum() / (ratios.size + K))
    }

    private fun sameKind(task: SyncTask, kind: String?) =
        task.kind.orEmpty().trim().equals(kind.orEmpty().trim(), ignoreCase = true)

    fun plan(task: SyncTask): Plan = if (task.shape == null) plain(task) else shaped(task)

    private fun claude(millis: Long, why: String?, kind: String?, variance: Double): Estimate {
        val typical = Math.round(millis * claudeBias(kind))
        return Estimate(typical, Math.round(typical * exp(Z * sqrt(variance))), Source.CLAUDE, why?.takeIf { it.isNotBlank() })
    }

    private fun plain(task: SyncTask): Plan {
        val learned = learnedEstimate(task.kind, past)
        val sameKind = past.filter { it.timed && sameKind(it.kind, task.kind.orEmpty()) }.map { ln(it.spentMillis.toDouble()) }
        val fallback = Level(ln(learned.millis.toDouble()), PRIOR_VARIANCE, 0)
        // With too few of this kind for a median, what there is still counts a little.
        val level = if (sameKind.size in 1..2) pool(sameKind, fallback) else fallback
        val variance = if (sameKind.size > 2) pool(sameKind, fallback).variance else level.variance
        // What was guessed from the title when the task was added stays: later rates are for
        // later tasks. One broken down and undone goes back to the plain figure.
        val titled = if (!task.estimateGuessed || task.claudeMillis > 0 || itemMap(task.itemsJson).isNotEmpty()) null
            else history.guess(task.title)?.takeIf { it.fromWords || sameKind.isEmpty() }
        val estimate = when {
            !task.estimateGuessed -> Estimate(task.estimatedDurationMillis, task.estimatedDurationMillis, Source.YOURS)
            task.claudeMillis > 0 -> claude(task.claudeMillis, task.claudeWhy, task.kind, variance)
            titled != null -> Estimate(
                task.estimatedDurationMillis, task.estimatedDurationMillis, Source.APP,
                titled.why.takeIf { titled.millis == task.estimatedDurationMillis },
            )
            sameKind.isEmpty() && learned.why == null -> Estimate(learned.millis, learned.millis, Source.APP)
            else -> {
                val typical = if (sameKind.size in 1..2) Math.round(exp(level.mean)) else learned.millis
                Estimate(typical, Math.round(typical * exp(Z * sqrt(variance))), Source.APP, learned.why)
            }
        }
        val total = if (estimate.source == Source.YOURS) estimate.upper else roundUp(estimate.upper)
        return Plan(estimate, emptyList(), total)
    }

    private fun shaped(task: SyncTask): Plan {
        val units = task.shape == UNITS
        val weight = effortWeight(task.kind)
        val peers = timedItems.filter { it.task.shape == task.shape }
        fun log(t: Timed) = ln(t.millis.toDouble()) - if (units) weight * ln(ordinary(t.item.effort)) else 0.0
        val prior = Level(ln((if (units) UNIT_PRIOR else STEP_PRIOR).toDouble()), PRIOR_VARIANCE, 0)
        val global = pool(peers.map(::log), prior)
        // A set learns from its course, then from itself; a step from others of its name.
        val set = pool(
            peers.filter { it.task.id == task.id }.map(::log),
            pool(peers.filter { it.task.id != task.id && sameKind(it.task, task.kind) }.map(::log), global),
        )
        val plans = items(task).map { item ->
            val level = if (units) {
                set
            } else {
                val named = peers.filter { it.item.name.equals(item.name, ignoreCase = true) }
                pool(
                    named.filter { sameKind(it.task, task.kind) }.map(::log),
                    pool(named.filter { !sameKind(it.task, task.kind) }.map(::log), global),
                )
            }
            val typical = Math.round(exp(level.mean + if (units) weight * ln(ordinary(item.effort)) else 0.0))
            val estimate = when {
                item.userMillis > 0 -> Estimate(item.userMillis, item.userMillis, Source.YOURS)
                item.claudeMillis > 0 -> claude(item.claudeMillis, item.why, task.kind, level.variance)
                else -> Estimate(
                    typical, Math.round(typical * exp(Z * sqrt(level.variance))),
                    if (item.effort > 0) Source.CLAUDE else Source.APP,
                    item.why.takeIf { item.effort > 0 && it.isNotBlank() },
                )
            }
            ItemPlan(item, isDone(item, task), estimate)
        }
        val left = plans.filter { !it.done }.map { it.estimate }
        val typical = left.sumOf { it.typical }
        // Items vary on their own, but a slow set is slow all through.
        val own = left.sumOf { ((it.upper - it.typical) / Z).let { sd -> sd * sd } }
        val shared = if (units) {
            left.filter { it.source != Source.YOURS }.sumOf { it.typical } * sqrt(set.variance / (set.n + K))
        } else {
            0.0
        }
        val upper = typical + (Z * sqrt(own + shared * shared)).toLong()
        // One figure the app filled in makes the total partly the app's.
        val source = plans.map { it.estimate.source }.minOrNull() ?: Source.APP
        // Time spent that no finished item accounts for, from before the breakdown too,
        // comes off what is left. A finished item with no timed session accounts for its figure.
        val times = marked(task)
        val open = plans.filter { !it.done }.map { it.item.id.lowercase() }.toSet()
        val accounted = times.filterKeys { it !in open }.values.sum() +
            plans.filter { it.done && it.item.id.lowercase() !in times }.sumOf { it.estimate.upper }
        val credit = (task.spentDurationMillis - accounted).coerceAtLeast(0)
        val unfinished = (upper - credit)
            .coerceAtLeast(if (left.isEmpty()) 0 else reserveMillis(upper, task.minimumBlockMillis))
        val total = task.spentDurationMillis + unfinished.coerceAtLeast(60_000)
        return Plan(Estimate(typical, upper, source), plans, total)
    }

    private fun roundUp(millis: Long): Long = (millis + 59_999) / 60_000 * 60_000

    /** Open tasks with their estimate brought up to date; a user's own number stands. */
    fun replan(): Map<String, Long> = all.filter { !it.completed && (it.shape != null || it.estimateGuessed) }
        .associate { it.id to plan(it).totalMillis.coerceAtLeast(1) }
}

fun replan(tasks: List<SyncTask>): List<SyncTask> {
    val estimates = Learning(tasks).replan()
    return tasks.map { task -> estimates[task.id]?.let { task.copy(estimatedDurationMillis = it) } ?: task }
}

fun SyncTask.toPastTask() = PastTask(
    title, kind, estimatedDurationMillis, spentDurationMillis, completed, spentJson, partsJson,
    given = !estimateGuessed && shape == null,
    listName = listName, location = location, hoursSpec = hoursSpec, deadlineMillis = deadlineEpochMillis,
)

/** "about 40 min, up to 55 min (suggested)". */
fun Estimate.label(): String {
    val range = if (upper - typical < 60_000) durationWords(upper) else "about ${durationWords(typical)}, up to ${durationWords(upper)}"
    return "$range (${source.label}${why?.let { ": $it" }.orEmpty()})"
}
