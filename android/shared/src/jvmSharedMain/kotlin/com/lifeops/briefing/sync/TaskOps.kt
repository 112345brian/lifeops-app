package com.lifeops.briefing.sync

import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/*
 * Phone-local tasks shared between devices through a synced folder. Each device
 * writes only its own operations file; every device merges all of them.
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
) {
    val remainingDurationMillis: Long
        get() = if (completed) 0 else estimatedDurationMillis - completedDurationMillis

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
    )
}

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
                "completed", "splittable" -> flag()
                "dependenciesJson", "pinnedBlocksJson" -> text()
                "recurrenceJson", "sourceProvider", "sourceId", "sourceJson" -> optionalText()
                else -> null
            }
        }
    }
}

fun parseOps(content: String): List<TaskOp> = content.lineSequence().mapNotNull(TaskOp::parse).toList()

/** The tasks that exist after [ops]. Ordered by ID. */
fun materialize(ops: Collection<TaskOp>): List<SyncTask> =
    ops.groupBy { it.id }.toSortedMap().mapNotNull { (id, forTask) ->
        if (forTask.any { it.set == null }) return@mapNotNull null
        val fields = mutableMapOf<String, Any?>()
        forTask.sortedWith(compareBy<TaskOp> { it.at }.thenBy { it.device }.thenBy { it.set.toSortedString() })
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
            completedDurationMillis = minOf(fields["completedDurationMillis"] as? Long ?: 0, estimate),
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
    val known = materialize(log).mapTo(mutableSetOf()) { it.id }
    log.forEach { if (it.set == null) known.add(it.id) }
    val puts = after.mapNotNull { task ->
        val previous = old[task.id]?.fields()
        val set = if (previous == null) {
            if (task.id in known) return@mapNotNull null
            task.fields()
        } else {
            task.fields().filter { (k, v) -> previous[k] != v }
        }
        if (set.isEmpty()) null else TaskOp(device, ++clock, task.id, set)
    }
    val kept = after.mapTo(mutableSetOf()) { it.id }
    val deletes = before.filter { it.id !in kept }.map { TaskOp(device, ++clock, it.id, null) }
    return puts + deletes
}
