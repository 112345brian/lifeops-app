package com.lifeops.briefing.sync

import com.lifeops.briefing.tasks.routine
import com.lifeops.briefing.tasks.adopted
import com.lifeops.briefing.tasks.settled
import com.lifeops.briefing.tasks.wasSplit
import com.lifeops.briefing.tasks.isSubtask
import com.lifeops.briefing.tasks.isRepeatSubtask
import com.lifeops.briefing.MAX_LOG_MILLIS
import com.lifeops.briefing.logEntries
import com.lifeops.briefing.logJson
import com.lifeops.briefing.STEPS
import com.lifeops.briefing.tasks.REMOVED_PART
import com.lifeops.briefing.tasks.partOrder
import com.lifeops.briefing.tasks.partOrderJson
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
import com.lifeops.briefing.tags.PRIORITY_AUTO
import com.lifeops.briefing.tags.PRIORITY_FROM_TAG
import com.lifeops.briefing.tags.PRIORITY_PICKED
import com.lifeops.briefing.tags.decodeTags
import com.lifeops.briefing.tags.encodeTags
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/*
 * Phone-local tasks shared between devices as an append-only set of operations.
 * Every device merges all of them.
 *
 * Merge rule: a delete is final, except one made by rolling a missed repeat (see
 * [TaskOp.seen]). Otherwise each field takes the value with the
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
    /** Its tags, in the order they were added; see [com.lifeops.briefing.tags]. */
    val tags: List<String> = emptyList(),
    /** Whether [priority] is the user's or a tag's; see [com.lifeops.briefing.tags.PRIORITY_AUTO]. */
    val prioritySource: Int = PRIORITY_AUTO,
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
    /** Where the user moved it in the list, see [placedUnder]; null if never moved. */
    val placedAfter: String? = null,
    /** When a repeating task that waits for this comes round again, that one gets a new
     * open copy of this. */
    val freshEachRepeat: Boolean = false,
    /** The calendar this task is copied to, see [com.lifeops.briefing.calendar.chosenCalendar];
     * null follows its tags and the default. */
    val syncCalendar: String? = null,
    /** This task's parts and their order, {"part id": order}; -1 for one taken out, which stays
     * so that devices learn of it. Not [partsJson], which is about portions of the work.
     * Read and write it with [com.lifeops.briefing.tasks.partIds] and its neighbours; on the
     * wire each part is its own field. */
    val partOrderJson: String = "{}",
    /** The task this is a subtask of; null at top level. Ask [com.lifeops.briefing.tasks.TaskTree]. */
    val parentId: String? = null,
    /** Each part waits for the one before it. */
    val partsInOrder: Boolean = false,
    /** The task takes no time of its own, only its parts do. [estimatedDurationMillis] stays
     * above zero for builds that require it; planners are to count it as nothing. */
    val noOwnWork: Boolean = false,
    /** Something outside the list, in the user's words; null for nothing. */
    val waitingOn: String? = null,
    /** When to ask again about [waitingOn]. */
    val checkAgainEpochMillis: Long? = null,
    /** Null where it was never noted. */
    val createdAtEpochMillis: Long? = null,
    /** When it was finished; null while open, or where it was never noted. */
    val completedAtEpochMillis: Long? = null,
    /** The days a repeating series was done, date to "done", or "" once taken back.
     * Every instance of the series reads the same one, merged from all devices. */
    val daysJson: String = "{}",
    /** Set on a routine's task; see [com.lifeops.briefing.tasks.RoutineSettings]. */
    val routineJson: String? = null,
    /** [{"at":epoch millis}, {"before":minutes ahead of the due time}]. */
    val remindersJson: String = "[]",
    /** Why an AI broke it down or sized it so, with what that covers; see
     * [com.lifeops.briefing.ai.ownAssessment]. */
    val assessment: String? = null,
) {
    val spentDurationMillis: Long
        get() = spentMillis(completedDurationMillis, spentJson)

    /** Nothing is left of a switched-off routine, so no list or plan takes it up. */
    val remainingDurationMillis: Long
        get() = if (routine?.off == true) 0L
        else remainingMillis(estimatedDurationMillis, spentDurationMillis, minimumBlockMillis, completed)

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
        "tags" to encodeTags(tags),
        // What a device that still has lists reads: the first tag.
        "listName" to tags.firstOrNull(),
        "prioritySource" to prioritySource.toLong(),
        "hoursSpec" to hoursSpec,
        "wholeBlock" to wholeBlock,
        "dropIfMissed" to dropIfMissed,
        "notes" to notes,
        "location" to location,
        "colour" to colour,
        "bufferBeforeMinutes" to bufferBeforeMinutes.toLong(),
        "bufferAfterMinutes" to bufferAfterMinutes.toLong(),
        "placedAfter" to placedAfter,
        "freshEachRepeat" to freshEachRepeat,
        "syncCalendar" to syncCalendar,
        "parentId" to parentId,
        "partsInOrder" to partsInOrder,
        "noOwnWork" to noOwnWork,
        "waitingOn" to waitingOn,
        "checkAgainEpochMillis" to checkAgainEpochMillis,
        "createdAtEpochMillis" to createdAtEpochMillis,
        "completedAtEpochMillis" to completedAtEpochMillis,
        "remindersJson" to remindersJson,
        "assessment" to assessment,
        "routineJson" to routineJson,
    ) + partOrder(partOrderJson).mapKeys { HAS + it.key } + logEntries(spentJson).mapKeys { SPENT + it.key } + dayEntries(daysJson).mapKeys { DAY + it.key } + partMarks(partsJson).mapKeys { PART + it.key } +
        itemMap(itemsJson).flatMap { (id, props) -> props.map { "$ITEM$id:${it.key}" to it.value.wire() } }

    private fun Any.wire(): Any = if (this is Int) toLong() else this
}

private const val SPENT = "spent:"
private const val PART = "part:"
private const val DAY = "day:"

/** [SyncTask.daysJson] as date to mark. */
fun dayEntries(json: String): Map<String, String> = JSONObject(json).let { o ->
    o.keys().asSequence().sorted().associateWith { o.getString(it) }
}

fun daysJson(entries: Map<String, String>): String =
    JSONObject().apply { entries.toSortedMap().forEach { (day, mark) -> put(day, mark) } }.toString()

/** The ID its repeating series started with. */
private fun seriesOf(id: String) = if (previousInstanceId(id) == null) id else id.substringBeforeLast('~')

private val stampOrder = compareBy<TaskOp> { it.at }.thenBy { it.device }
private const val HAS = "has:"
private const val ITEM = "item:"
/** Lets a repeat that was undone be made again, past its delete. */
private const val REVIVE = "revive"

/** One device's change to one task. [set] is null for a delete. */
data class TaskOp(
    val device: String, val at: Long, val id: String, val set: Map<String, Any?>?,
    /** Only on the delete of a missed repeat: the work its device knew of. Work it did
     * not know of brings the task back, so that dropping it cannot erase it. */
    val seen: Set<String>? = null,
) {
    fun toLine(): String = JSONObject().apply {
        put("v", 1)
        put("d", device)
        put("t", at)
        put("id", id)
        if (set == null) {
            put("del", true)
            seen?.let { put("missed", JSONArray(it.sorted())) }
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
                if (json.opt("del") == true) {
                    val missed = json.optJSONArray("missed")
                    val seen = missed?.let { list -> (0 until list.length()).mapTo(mutableSetOf()) { list.getString(it) } }
                    return TaskOp(device, at, id, null, seen)
                }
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
                "completed", "splittable", "estimateGuessed", "wholeBlock", "dropIfMissed", "freshEachRepeat",
                "partsInOrder", "noOwnWork", REVIVE -> flag()
                "dependenciesJson", "pinnedBlocksJson", "remindersJson" -> text()
                "checkAgainEpochMillis", "createdAtEpochMillis", "completedAtEpochMillis" ->
                    if (raw == null) Checked(null) else number(Long.MIN_VALUE..Long.MAX_VALUE)
                "recurrenceJson", "sourceProvider", "sourceId", "sourceJson", "kind", "shape", "claudeWhy", "sheet", "tags", "listName", "hoursSpec",
                "notes", "location", "colour", "placedAfter", "parentId", "waitingOn", "syncCalendar", "assessment", "routineJson" -> optionalText()
                "bufferBeforeMinutes", "bufferAfterMinutes" -> number(0..1440L)
                "claudeMillis" -> number(0..Long.MAX_VALUE / 1000)
                "prioritySource" -> number(PRIORITY_AUTO.toLong()..PRIORITY_PICKED.toLong())
                else -> when {
                    key.startsWith(SPENT) && key.length > SPENT.length -> number(0..MAX_LOG_MILLIS)
                    key.startsWith(PART) && key.length > PART.length -> text()
                    key.startsWith(DAY) && key.length > DAY.length -> text()
                    key.startsWith(HAS) && key.length > HAS.length -> number(REMOVED_PART..Long.MAX_VALUE)
                    key.startsWith(HOUR_KEY) && key.length > HOUR_KEY.length -> text()
                    key.startsWith(COST_KEY) && key.length > COST_KEY.length -> text()
                    key.startsWith(NEWS_KEY) && key.length > NEWS_KEY.length -> text()
                    key.startsWith(BOARDS_KEY) && key.length > BOARDS_KEY.length -> text()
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
fun materialize(ops: Collection<TaskOp>): List<SyncTask> {
    // A series' days are counted from every instance's operations, a deleted one's
    // too: two devices finishing one instance on different days did it twice.
    val days = mutableMapOf<String, MutableMap<String, String>>()
    ops.filter { op -> op.set?.keys?.any { it.startsWith(DAY) } == true }.sortedWith(stampOrder).forEach { op ->
        val series = days.getOrPut(seriesOf(op.id)) { mutableMapOf() }
        op.set!!.forEach { (key, value) ->
            if (key.startsWith(DAY) && value is String) series[key.removePrefix(DAY)] = value
        }
    }
    val tasks = ops.groupBy { it.id }.toSortedMap().mapNotNull { (id, forTask) ->
        if (isDeleted(forTask)) return@mapNotNull null
        val fields = mutableMapOf<String, Any?>()
        var tags = emptyList<String>()
        forTask.filter { it.set != null }.sortedWith(compareBy<TaskOp> { it.at }.thenBy { it.device }.thenBy { it.set.toSortedString() })
            .forEach { op ->
                val set = op.set!!
                // A device that still has lists says only which list it is in.
                if ("tags" in set) tags = decodeTags(set["tags"] as? String)
                else if ("listName" in set) {
                    tags = relisted(tags, fields["listName"] as? String, set["listName"] as? String)
                }
                // Nor does it say whose a priority is: one it changes is the user's.
                val priority = set["priority"]
                if (priority != null && "prioritySource" !in set && "priority" in fields && fields["priority"] != priority) {
                    fields["prioritySource"] = if (priority == 0L) PRIORITY_PICKED.toLong() else PRIORITY_AUTO.toLong()
                }
                fields.putAll(set)
            }
        val title = fields["title"] as? String ?: return@mapNotNull null
        val estimate = fields["estimatedDurationMillis"] as? Long ?: return@mapNotNull null
        val earliest = fields["earliestStartEpochMillis"] as? Long ?: return@mapNotNull null
        val provider = fields["sourceProvider"] as? String
        val sourceId = fields["sourceId"] as? String
        val paired = provider != null && sourceId != null
        SyncTask(
            id = id,
            daysJson = daysJson(days[seriesOf(id)].orEmpty()),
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
            tags = tags,
            prioritySource = (fields["prioritySource"] as? Long)?.toInt() ?: PRIORITY_AUTO,
            hoursSpec = fields["hoursSpec"] as? String,
            wholeBlock = fields["wholeBlock"] as? Boolean ?: false,
            dropIfMissed = fields["dropIfMissed"] as? Boolean ?: false,
            notes = fields["notes"] as? String,
            location = fields["location"] as? String,
            colour = fields["colour"] as? String,
            bufferBeforeMinutes = (fields["bufferBeforeMinutes"] as? Long ?: 0).toInt(),
            bufferAfterMinutes = (fields["bufferAfterMinutes"] as? Long ?: 0).toInt(),
            placedAfter = fields["placedAfter"] as? String,
            // Never said: a subtask from before this was a setting had it.
            freshEachRepeat = fields["freshEachRepeat"] as? Boolean ?: isSubtask(id),
            syncCalendar = fields["syncCalendar"] as? String,
            partOrderJson = partOrderJson(
                fields.filterKeys { it.startsWith(HAS) }.entries
                    .associate { it.key.removePrefix(HAS) to it.value as Long },
            ),
            parentId = fields["parentId"] as? String,
            partsInOrder = fields["partsInOrder"] as? Boolean ?: false,
            noOwnWork = fields["noOwnWork"] as? Boolean ?: false,
            waitingOn = fields["waitingOn"] as? String,
            checkAgainEpochMillis = fields["checkAgainEpochMillis"] as? Long,
            createdAtEpochMillis = fields["createdAtEpochMillis"] as? Long,
            completedAtEpochMillis = fields["completedAtEpochMillis"] as? Long,
            remindersJson = fields["remindersJson"] as? String ?: "[]",
            assessment = fields["assessment"] as? String,
            routineJson = fields["routineJson"] as? String,
            itemsJson = itemsJson(
                fields.entries.filter { it.key.startsWith(ITEM) && it.value != null }
                    .groupBy { it.key.removePrefix(ITEM).substringBeforeLast(':') }
                    .mapValues { (_, props) -> props.associate { it.key.substringAfterLast(':') to it.value!! } },
            ),
        )
    }
    return settled(adopted(tasks))
}

/** [tags] once a device with lists moved the task from the list [was] to [now]:
 * the new one takes the old one's place, and the other tags stay. */
fun relisted(tags: List<String>, was: String?, now: String?): List<String> {
    val name = now?.takeIf { it.isNotBlank() }
    val at = tags.indexOf(was)
    val rest = if (at < 0) tags else tags.filterIndexed { i, _ -> i != at }
    return when {
        name == null || name in rest -> rest
        else -> rest.toMutableList().apply { add(maxOf(at, 0), name) }
    }
}

/** The estimate [id] had when it was last broken down, as far as [log] tells. */
fun estimateBeforeBreakdown(log: Collection<TaskOp>, id: String): Long? {
    var estimate: Long? = null
    var shaped = false
    var before: Long? = null
    log.filter { it.id == id && it.set != null }
        .sortedWith(compareBy<TaskOp> { it.at }.thenBy { it.device }.thenBy { it.set.toSortedString() })
        .forEach { op ->
            val set = op.set!!
            if ("shape" in set) {
                val now = set["shape"] != null
                if (now && !shaped) before = estimate
                shaped = now
            }
            (set["estimatedDurationMillis"] as? Long)?.let { estimate = it }
        }
    return before.takeIf { shaped }
}

private fun isDeleted(forTask: List<TaskOp>): Boolean {
    val deletes = forTask.filter { it.set == null }
    val at = deletes.maxOfOrNull { it.at } ?: return false
    if (forTask.any { it.at > at && it.set?.get(REVIVE) == true }) return false
    if (deletes.any { it.seen == null }) return true
    val seen = deletes.flatMapTo(mutableSetOf()) { it.seen.orEmpty() }
    return work(forTask).all { it in seen }
}

/** Time logged and finishes, each named so that devices can tell which they know of. */
private fun work(forTask: Collection<TaskOp>): Set<String> = buildSet {
    forTask.forEach { op ->
        // Each device that made a repeat instance made it for itself: an undo that
        // heard of one of them does not take back another's.
        if (previousInstanceId(op.id) != null && op.at <= 2 && op.set?.containsKey("title") == true) {
            add("made@${op.device}:${op.at}")
        }
        op.set?.forEach { (key, value) ->
            if (key.startsWith(SPENT) && value is Long && value > 0) add(key)
            if (key == "completed" && value == true) add("done@${op.device}:${op.at}")
        }
    }
}

/** A timer's session written straight into the log, for a task that is no longer listed. */
fun sessionOp(device: String, at: Long, id: String, entry: String, millis: Long, part: String?) =
    TaskOp(device, at, id, buildMap {
        put(SPENT + entry, millis)
        if (part != null) put(PART + entry, part)
    })

/** True when [id] is gone only because its missed repeat was rolled on. */
fun wasRolled(log: Collection<TaskOp>, id: String): Boolean {
    val forTask = log.filter { it.id == id }
    val deletes = forTask.filter { it.set == null }
    return deletes.isNotEmpty() && deletes.all { it.seen != null } && isDeleted(forTask)
}

/** This task with what was changed between [base] and [edited]; the rest is kept, so a
 * form saved late does not undo what arrived while it was open. */
fun SyncTask.withChanges(base: SyncTask, edited: SyncTask): SyncTask {
    val before = base.fields()
    val changed = edited.fields().filter { (key, value) -> before[key] != value }
    return materialize(listOf(TaskOp("edit", 1, id, fields() + changed))).single()
}

/** One line holding the whole task. */
fun SyncTask.encode(): String = TaskOp("task", 1, id, fields()).toLine()

fun decodeTask(line: String): SyncTask? = TaskOp.parse(line)?.let { materialize(listOf(it)).singleOrNull() }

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
    val latest = log.maxOfOrNull { it.at } ?: 0
    var clock = maxOf(now - 1, latest)
    val derived = mutableListOf<TaskOp>()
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
                // An undone breakdown says its total even where it is unchanged, past any
                // total of steps another device worked out without hearing of it.
                val undone = previous["shape"] != null && task.shape == null
                task.fields().filter { (k, v) ->
                    (undone && k == "estimatedDurationMillis") || (previous[k] != v && !(k in known && known[k] == v))
                }
            }
            // A repeat undone and then finished again.
            task.id in deleted && task.id !in said && (isRepeat(task) || isRepeatSubtask(task.id)) ->
                task.fields() + (REVIVE to true)
            task.id in deleted -> return@mapNotNull null
            task.id in said -> {
                // What the log says stands, but time logged here is added, never dropped.
                val there = said.getValue(task.id).fields()
                task.fields().filter { (k, _) -> (k.startsWith(SPENT) || k.startsWith(PART)) && k !in there }
            }
            else -> {
                // Stamped oldest, like a repeat: a device that splits the same list
                // later must not undo what was done to its subtasks meanwhile.
                if (isSubtask(task.id)) seed = 1
                if (isRepeat(task)) {
                    // Each device that finishes the same instance makes this one. It is
                    // stamped oldest, so no later change anywhere is overwritten by it.
                    val from = previousInstanceId(task.id)?.let(now2::get)
                    seed = if (from == null || isUntouchedSuccessor(from, task)) 1 else 2
                }
                task.fields()
            }
        }
        // A figure the app worked out is stamped just past what was seen, not with the
        // time, so a number the user gave on a device not yet heard from still wins.
        val estimate = "estimatedDurationMillis"
        // The total of steps already there is the app's figure too: a device that has
        // not heard they were undone must not put it back over the restored number.
        val workedOut = task.estimateGuessed || (task.shape != null && previous?.get("shape") != null)
        var own = set
        if (previous != null && workedOut && estimate in own && "estimateGuessed" !in own) {
            derived += TaskOp(device, latest + 1, task.id, mapOf(estimate to own[estimate]))
            own = own - estimate
        }
        // The two halves of each of these are read together, so they are said together.
        val all = task.fields()
        // An older build's part is also in what the log says the parent waits for, which the
        // list here no longer shows: taking it out says that too, or the parent waits for it.
        if (previous != null && own.any { (key, value) -> key.startsWith(HAS) && value == REMOVED_PART }) {
            own = own + ("dependenciesJson" to all["dependenciesJson"])
        }
        if ("priority" in own || "prioritySource" in own) {
            own = own + ("priority" to all["priority"]) + ("prioritySource" to all["prioritySource"])
        }
        if ("listName" in own) own = own + ("tags" to all["tags"])
        // A priority a tag gave is the app's figure as well.
        val given = task.prioritySource == PRIORITY_FROM_TAG ||
            previous?.get("prioritySource") == PRIORITY_FROM_TAG.toLong() && task.prioritySource == PRIORITY_AUTO
        if (previous != null && given && "priority" in own) {
            derived += TaskOp(device, latest + 1, task.id, own.filterKeys { it == "priority" || it == "prioritySource" })
            own = own - "priority" - "prioritySource"
        }
        // Splitting a list is the app's doing too, and gives way to the user's changes.
        if (previous != null && previous["shape"] == STEPS && wasSplit(task) && own.isNotEmpty()) {
            derived += TaskOp(device, latest + 1, task.id, own)
            own = emptyMap()
        }
        if (own.isEmpty()) null else TaskOp(device, seed ?: ++clock, task.id, own)
    }
    val kept = after.mapTo(mutableSetOf()) { it.id }
    val deletes = before.filter { it.id !in kept && (it.id in said || it.id !in deleted) }.map { gone ->
        // Missed, and a later one of its series is here: rolled on, not deleted by the user.
        val due = gone.deadlineEpochMillis
        val rolled = gone.dropIfMissed && !gone.completed && due != null && due < now &&
            after.any { later -> generateSequence(previousInstanceId(later.id), ::previousInstanceId).any { it == gone.id } }
        // Taking back a finish removes the next one this device made, not one another
        // device made by finishing the same instance.
        val undone = previousInstanceId(gone.id)?.let { from ->
            old[from]?.completed == true && now2[from]?.completed == false
        } == true
        TaskOp(device, ++clock, gone.id, null, if (rolled || undone) work(log.filter { it.id == gone.id }) else null)
    }
    return puts + derived + deletes
}
