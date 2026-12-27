package com.lifeops.briefing.sync

import com.lifeops.briefing.MAX_LOG_MILLIS
import com.lifeops.briefing.logEntries
import com.lifeops.briefing.logJson
import com.lifeops.briefing.STEPS
import com.lifeops.briefing.UNITS
import com.lifeops.briefing.itemMap
import com.lifeops.briefing.itemsJson
import com.lifeops.briefing.partMarks
import com.lifeops.briefing.partsJson
import com.lifeops.briefing.data.isRepeat
import com.lifeops.briefing.data.isUntouchedSuccessor
import com.lifeops.briefing.data.previousInstanceId
import com.lifeops.briefing.remainingMillis
import com.lifeops.briefing.spentMillis
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/*
 * Phone-local tasks shared between devices as an append-only set of operations.
 * Every device merges all of them.
 *
 * Merge rule: a delete is final. Otherwise each field takes the value with the
 * highest (time, device, value). Merging is a set union, so file order,
 * duplicates and late arrivals do not change the result.
 */

/** Mirrors the phone's owned_tasks row, field for field. */
data class SyncTask(
    val id: String,
    val title: String,
    val estimatedDurationMillis: Long,
    val completedDurationMillis: Long = 0,
    val earliestStartEpochMillis: Long,
    val deadlineEpochMillis: Long? = null,
    val priority: Int = 0,
    val completed: Boolean = false,
    val splittable: Boolean = false,
    val minimumBlockMillis: Long = 15 * 60_000L,
    val dependenciesJson: String = "[]",
    val pinnedBlocksJson: String = "[]",
    val recurrenceJson: String? = null,
    val sourceProvider: String? = null,
    val sourceId: String? = null,
    val sourceJson: String? = null,
    /** Timed sessions, see [logEntries]. On the wire each is its own field, so devices add up. */
    val spentJson: String = "{}",
    /** Which sessions finished a portion, and its name; see [partMarks]. */
    val partsJson: String = "{}",
    val kind: String? = null,
    /** The app filled the estimate in; the user gave none. */
    val estimateGuessed: Boolean = false,
    /** null (plain), "steps" or "units". */
    val shape: String? = null,
    /** Steps or items; on the wire each property of each is its own field. */
    val itemsJson: String = "{}",
    /** Claude's revision of the whole estimate, 0 for none; never the user's number. */
    val claudeMillis: Long = 0,
    val claudeWhy: String? = null,
    /** Path or link to the worksheet. */
    val sheet: String? = null,
    /** The list it is filed in, or null. */
    val listName: String? = null,
    /** Weekly scheduling hours ("mon-fri 09:00-17:00"); null for any time. */
    val hoursSpec: String? = null,
    /** To be done in one sitting, never split. */
    val wholeBlock: Boolean = false,
    /** A repeat that is missed moves on to the next one instead of staying overdue. */
    val dropIfMissed: Boolean = false,
    /** Plain text. */
    val notes: String? = null,
    val location: String? = null,
    /** "#RRGGBB" or null. */
    val colour: String? = null,
    /** Time kept free before and after the work. */
    val bufferBeforeMinutes: Int = 0,
    val bufferAfterMinutes: Int = 0,
) {
    val spentDurationMillis: Long
        get() = spentMillis(completedDurationMillis, spentJson)

    val remainingDurationMillis: Long
        get() = remainingMillis(estimatedDurationMillis, spentDurationMillis, minimumBlockMillis, completed)

    internal fun fields(): Map<String, Any?> = linkedMapOf(
        "title" to title,
        "estimatedDurationMillis" to estimatedDurationMillis,
        "completedDurationMillis" to completedDurationMillis,
        "earliestStartEpochMillis" to earliestStartEpochMillis,
        "deadlineEpochMillis" to deadlineEpochMillis,
        "priority" to priority.toLong(),
        "completed" to completed,
        "splittable" to splittable,
        "minimumBlockMillis" to minimumBlockMillis,
        "dependenciesJson" to dependenciesJson,
        "pinnedBlocksJson" to pinnedBlocksJson,
        "recurrenceJson" to recurrenceJson,
        "sourceProvider" to sourceProvider,
        "sourceId" to sourceId,
        "sourceJson" to sourceJson,
        "kind" to kind,
        "estimateGuessed" to estimateGuessed,
        "shape" to shape,
        "claudeMillis" to claudeMillis,
        "claudeWhy" to claudeWhy,
        "sheet" to sheet,
        "listName" to listName,
        "hoursSpec" to hoursSpec,
        "wholeBlock" to wholeBlock,
        "dropIfMissed" to dropIfMissed,
        "notes" to notes,
        "location" to location,
        "colour" to colour,
        "bufferBeforeMinutes" to bufferBeforeMinutes.toLong(),
        "bufferAfterMinutes" to bufferAfterMinutes.toLong(),
    ) + logEntries(spentJson).mapKeys { SPENT + it.key } + partMarks(partsJson).mapKeys { PART + it.key } +
        itemMap(itemsJson).flatMap { (id, props) -> props.map { "$ITEM$id:${it.key}" to it.value.wire() } }

    private fun Any.wire(): Any = if (this is Int) toLong() else this
}

private const val SPENT = "spent:"
private const val PART = "part:"
private const val ITEM = "item:"
/** Lets a repeat that was undone be made again, past its delete. */
private const val REVIVE = "revive"

/** One device's change to one task. [set] is null for a delete. */
data class TaskOp(val device: String, val at: Long, val id: String, val set: Map<String, Any?>?) {
    fun toLine(): String = JSONObject().apply {
        put("v", 1)
        put("d", device)
        put("t", at)
        put("id", id)
        if (set == null) {
            put("del", true)
        } else {
            put("set", JSONObject().also { json -> set.forEach { (k, v) -> json.put(k, v ?: JSONObject.NULL) } })
        }
    }.toString()

    companion object {
        /** Far beyond any real clock; a larger stamp is corruption. */
        private const val MAX_AT = 100_000_000_000_000L

        /** Null for anything half-written, damaged or from a newer format. */
        fun parse(line: String): TaskOp? {
            val text = line.trim()
            if (!text.startsWith("{") || !text.endsWith("}")) return null
            return try {
                val json = JSONTokener(text).nextValue() as? JSONObject ?: return null
                if (json.opt("v").asLong() != 1L) return null
                val device = (json.opt("d") as? String)?.takeIf { it.isNotBlank() } ?: return null
                val id = (json.opt("id") as? String)?.takeIf { it.isNotBlank() } ?: return null
                val at = json.opt("t").asLong()?.takeIf { it in 1..MAX_AT } ?: return null
                if (json.opt("del") == true) return TaskOp(device, at, id, null)
                val set = json.optJSONObject("set") ?: return null
                val fields = linkedMapOf<String, Any?>()
                set.keys().forEach { key ->
                    val raw = set.opt(key).takeUnless { it == JSONObject.NULL }
                    checked(key, raw)?.let { fields[key] = it.value }
                }
                TaskOp(device, at, id, fields)
            } catch (e: JSONException) {
                null
            }
        }

        private class Checked(val value: Any?)

        private fun Any?.asLong(): Long? = when (this) {
            is Int -> toLong()
            is Long -> this
            else -> null
        }

        /** A field of the wrong type or range is dropped, not the whole line. */
        private fun checked(key: String, raw: Any?): Checked? {
            fun text() = (raw as? String)?.let(::Checked)
            fun number(range: LongRange) = raw.asLong()?.takeIf { it in range }?.let(::Checked)
            fun flag() = (raw as? Boolean)?.let(::Checked)
            fun optionalText() = if (raw == null) Checked(null) else text()
            return when (key) {
                "title" -> (raw as? String)?.takeIf { it.isNotBlank() }?.let(::Checked)
                "estimatedDurationMillis", "minimumBlockMillis" -> number(1..Long.MAX_VALUE)
                "completedDurationMillis" -> number(0..Long.MAX_VALUE)
                "earliestStartEpochMillis" -> number(Long.MIN_VALUE..Long.MAX_VALUE)
                "deadlineEpochMillis" -> if (raw == null) Checked(null) else number(Long.MIN_VALUE..Long.MAX_VALUE)
                "priority" -> number(Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong())
                "completed", "splittable", "estimateGuessed", "wholeBlock", "dropIfMissed", REVIVE -> flag()
                "dependenciesJson", "pinnedBlocksJson" -> text()
                "recurrenceJson", "sourceProvider", "sourceId", "sourceJson", "kind", "shape", "claudeWhy", "sheet", "listName", "hoursSpec",
                "notes", "location", "colour" -> optionalText()
                "bufferBeforeMinutes", "bufferAfterMinutes" -> number(0..1440L)
                "claudeMillis" -> number(0..Long.MAX_VALUE / 1000)
                else -> when {
                    key.startsWith(SPENT) && key.length > SPENT.length -> number(0..MAX_LOG_MILLIS)
                    key.startsWith(PART) && key.length > PART.length -> text()
                    key.startsWith(HOUR_KEY) && key.length > HOUR_KEY.length -> text()
                    key.startsWith(ITEM) -> when (key.substringAfterLast(':')) {
                        "name", "why" -> text()
                        "done", "gone" -> flag()
                        "order", "effort" -> number(0..100_000L)
                        "user", "claude" -> number(0..Long.MAX_VALUE / 1000)
                        else -> null
                    }
                    else -> null
                }
            }
        }
    }
}

fun parseOps(content: String): List<TaskOp> = content.lineSequence().mapNotNull(TaskOp::parse).toList()

/** The tasks that exist after [ops]. Ordered by ID. */
fun materialize(ops: Collection<TaskOp>): List<SyncTask> =
    ops.groupBy { it.id }.toSortedMap().mapNotNull { (id, forTask) ->
        val deletedAt = forTask.filter { it.set == null }.maxOfOrNull { it.at }
        if (deletedAt != null && forTask.none { it.at > deletedAt && it.set?.get(REVIVE) == true }) {
            return@mapNotNull null
        }
        val fields = mutableMapOf<String, Any?>()
        forTask.filter { it.set != null }.sortedWith(compareBy<TaskOp> { it.at }.thenBy { it.device }.thenBy { it.set.toSortedString() })
            .forEach { fields.putAll(it.set!!) }
        val title = fields["title"] as? String ?: return@mapNotNull null
        val estimate = fields["estimatedDurationMillis"] as? Long ?: return@mapNotNull null
        val earliest = fields["earliestStartEpochMillis"] as? Long ?: return@mapNotNull null
        val provider = fields["sourceProvider"] as? String
        val sourceId = fields["sourceId"] as? String
        val paired = provider != null && sourceId != null
        SyncTask(
            id = id,
            title = title,
            estimatedDurationMillis = estimate,
            completedDurationMillis = fields["completedDurationMillis"] as? Long ?: 0,
            earliestStartEpochMillis = earliest,
            deadlineEpochMillis = fields["deadlineEpochMillis"] as? Long,
            priority = (fields["priority"] as? Long ?: 0).toInt(),
            completed = fields["completed"] as? Boolean ?: false,
            splittable = fields["splittable"] as? Boolean ?: false,
            minimumBlockMillis = fields["minimumBlockMillis"] as? Long ?: (15 * 60_000L),
            dependenciesJson = fields["dependenciesJson"] as? String ?: "[]",
            pinnedBlocksJson = fields["pinnedBlocksJson"] as? String ?: "[]",
            recurrenceJson = fields["recurrenceJson"] as? String,
            sourceProvider = provider.takeIf { paired },
            sourceId = sourceId.takeIf { paired },
            sourceJson = fields["sourceJson"] as? String,
            spentJson = logJson(
                fields.filterKeys { it.startsWith(SPENT) }.entries
                    .associate { it.key.removePrefix(SPENT) to it.value as Long },
            ),
            partsJson = partsJson(
                fields.filterKeys { it.startsWith(PART) }.entries
                    .associate { it.key.removePrefix(PART) to it.value as String },
            ),
            kind = fields["kind"] as? String,
            estimateGuessed = fields["estimateGuessed"] as? Boolean ?: false,
            shape = (fields["shape"] as? String)?.takeIf { it == STEPS || it == UNITS },
            claudeMillis = fields["claudeMillis"] as? Long ?: 0,
            claudeWhy = fields["claudeWhy"] as? String,
            sheet = fields["sheet"] as? String,
            listName = fields["listName"] as? String,
            hoursSpec = fields["hoursSpec"] as? String,
            wholeBlock = fields["wholeBlock"] as? Boolean ?: false,
            dropIfMissed = fields["dropIfMissed"] as? Boolean ?: false,
            notes = fields["notes"] as? String,
            location = fields["location"] as? String,
            colour = fields["colour"] as? String,
            bufferBeforeMinutes = (fields["bufferBeforeMinutes"] as? Long ?: 0).toInt(),
            bufferAfterMinutes = (fields["bufferAfterMinutes"] as? Long ?: 0).toInt(),
            itemsJson = itemsJson(
                fields.entries.filter { it.key.startsWith(ITEM) && it.value != null }
                    .groupBy { it.key.removePrefix(ITEM).substringBeforeLast(':') }
                    .mapValues { (_, props) -> props.associate { it.key.substringAfterLast(':') to it.value!! } },
            ),
        )
    }

private fun Map<String, Any?>?.toSortedString() = this?.toSortedMap()?.toString().orEmpty()

/**
 * The operations that turn [before] into [after]. [log] is what this device has
 * already seen: new stamps go past all of it, so a change made after seeing
 * another one wins even if this clock is behind.
 *
 * A task missing from [before] that [log] already knows is not new (a first run
 * or a restore), so what [log] says about it stands.
 */
fun changes(
    log: Collection<TaskOp>,
    before: List<SyncTask>,
    after: List<SyncTask>,
    device: String,
    now: Long,
): List<TaskOp> {
    var clock = maxOf(now - 1, log.maxOfOrNull { it.at } ?: 0)
    val old = before.associateBy { it.id }
    val said = materialize(log).associateBy { it.id }
    val deleted = log.filter { it.set == null }.mapTo(mutableSetOf()) { it.id }
    val now2 = after.associateBy { it.id }
    val puts = after.mapNotNull { task ->
        val previous = old[task.id]?.fields()
        var seed: Long? = null
        val set = when {
            previous != null -> {
                // What the log already says was not changed here: a sync cut short
                // leaves the table ahead of [before].
                val known = said[task.id]?.fields().orEmpty()
                task.fields().filter { (k, v) -> previous[k] != v && !(k in known && known[k] == v) }
            }
            // A repeat undone and then finished again.
            task.id in deleted && task.id !in said && isRepeat(task) -> task.fields() + (REVIVE to true)
            task.id in deleted -> return@mapNotNull null
            task.id in said -> {
                // What the log says stands, but time logged here is added, never dropped.
                val there = said.getValue(task.id).fields()
                task.fields().filter { (k, _) -> (k.startsWith(SPENT) || k.startsWith(PART)) && k !in there }
            }
            else -> {
                if (isRepeat(task)) {
                    // Each device that finishes the same instance makes this one. It is
                    // stamped oldest, so no later change anywhere is overwritten by it.
                    val from = previousInstanceId(task.id)?.let(now2::get)
                    seed = if (from == null || isUntouchedSuccessor(from, task)) 1 else 2
                }
                task.fields()
            }
        }
        if (set.isEmpty()) null else TaskOp(device, seed ?: ++clock, task.id, set)
    }
    val kept = after.mapTo(mutableSetOf()) { it.id }
    val deletes = before.filter { it.id !in kept && (it.id in said || it.id !in deleted) }.map { TaskOp(device, ++clock, it.id, null) }
    return puts + deletes
}
