package com.lifeops.desktop

import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.withChanges
import com.lifeops.briefing.tasks.Blocker
import com.lifeops.briefing.tasks.LinkResult
import com.lifeops.briefing.tasks.PartRules
import com.lifeops.briefing.tasks.linkIds
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId

/** Parts, waits-for and waiting-on in the MCP tools (issue #32). */
internal object McpParts {
    private fun ids(description: String) = JSONObject().put("type", "array")
        .put("items", JSONObject().put("type", "string")).put("description", description)

    /** What add_task and edit_task also take; waits_for they already did. */
    fun fields(field: (String, String) -> JSONObject): Array<Pair<String, JSONObject>> = arrayOf(
        "parts" to ids("Ids of the tasks that are its parts, first to last, replacing those there; it cannot be " +
            "finished before them. Parts and waits_for are one link: those named in waits_for stay. Empty takes " +
            "the rest out; the tasks stay"),
        "parts_in_order" to field("boolean", "Each part waits for the one before it"),
        "waiting_on" to field("string", "Something outside the list it is waiting on, in the user's words; empty clears it"),
        "check_again" to field("string", "When to ask again about waiting_on: 2027-01-04 or 2027-01-04 18:00; empty removes it"),
    )

    /** What list_tasks also takes. */
    fun listFields(field: (String, String) -> JSONObject): Array<Pair<String, JSONObject>> = arrayOf(
        "part_of" to field("string", "Only the parts of this task id, in their order, waiting ones included"),
        "waits_for" to field("string", "Only tasks that wait for this task id"),
        "waiting_on" to field("boolean", "Only tasks waiting on something outside the list"),
    )

    /** Whether [args] narrow list_tasks by these; what is asked for is then listed though it waits. */
    fun narrows(args: JSONObject): Boolean =
        args.given("part_of") != null || args.given("waits_for") != null || args.given("waiting_on") == true

    /** [shown], narrowed by what [args] ask; [all] is every task. */
    fun filter(args: JSONObject, shown: List<SyncTask>, all: List<SyncTask>, rules: PartRules): List<SyncTask> {
        var out = shown
        args.text("waits_for")?.let { id -> out = out.filter { id in it.linkIds } }
        if (args.given("waiting_on") != null) {
            val only = requireNotNull(args.given("waiting_on") as? Boolean) { "waiting_on must be true or false" }
            if (only) out = out.filter { it.waitingOn != null }
        }
        args.text("part_of")?.let { id ->
            require(all.any { it.id == id }) { "No such task" }
            val byId = out.associateBy { it.id }
            out = rules.parts(id, all).mapNotNull { byId[it.id] }
        }
        return out
    }

    /** What one add_task or edit_task says about these. */
    class Links(
        private val parts: List<String>?,
        private val inOrder: Boolean?,
        /** Null leaves it; empty clears it. */
        private val waitingOn: String?,
        private val setCheck: Boolean,
        private val checkAgain: Long?,
        private val rules: PartRules,
    ) {
        /** What this same call says the task waits for, which [parts] does not take out. */
        private var waits: List<String> = emptyList()

        /** Throws, before anything is written, for what cannot be done to [draft], the task as it
         * is or is about to be; [all] holds the others and [waits] what it is to wait for. */
        fun check(draft: SyncTask, all: List<SyncTask>, waits: List<String>?) {
            val waiting = if (waitingOn == null) draft.waitingOn else cleanWaiting(waitingOn)
            require(checkAgain == null || waiting != null) { "check_again needs waiting_on" }
            this.waits = waits.orEmpty()
            // With no parts anywhere there is only waits-for, which the store itself checks.
            if (parts == null && (waits == null || all.none { it.partOrderJson != "{}" || it.partsInOrder })) return
            var graph = all.filter { it.id != draft.id } +
                if (waits == null) draft else draft.copy(dependenciesJson = "[]")
            parts?.let { graph = replaceParts(rules, graph, draft.id, it) }
            if (waits != null) graph.applied(rules.setWaitsFor(draft.id, waits, graph))
        }

        /** Writes it to the saved task [id] and gives that back as it then is. */
        fun apply(id: String, store: TaskStore): SyncTask {
            parts?.let {
                val before = store.list().tasks
                writeLinks(store, before, replaceParts(rules, before, id, it, waits))
            }
            return store.update(id) { task ->
                val waiting = if (waitingOn == null) task.waitingOn else cleanWaiting(waitingOn)
                task.copy(
                    partsInOrder = inOrder ?: task.partsInOrder,
                    waitingOn = waiting,
                    checkAgainEpochMillis = when {
                        waitingOn != null && waiting == null -> null
                        setCheck -> checkAgain
                        else -> task.checkAgainEpochMillis
                    },
                )
            }
        }
    }

    /** Reads [args]; nothing is written until [Links.apply]. */
    fun read(args: JSONObject, zone: ZoneId, rules: PartRules): Links {
        val parts = args.given("parts")?.let { value ->
            val array = requireNotNull(value as? JSONArray) { "parts must be a list" }
            (0 until array.length()).map { requireNotNull(array.opt(it) as? String) { "parts must be task ids" } }.distinct()
        }
        val inOrder = args.given("parts_in_order")?.let {
            requireNotNull(it as? Boolean) { "parts_in_order must be true or false" }
        }
        val again = args.text("check_again")
        return Links(parts, inOrder, args.text("waiting_on"), again != null, parseAvailable(again, zone), rules)
    }

    /** Adds what [task] says about these to its listing; [tasks] is every task. */
    fun describe(task: SyncTask, tasks: List<SyncTask>, out: JSONObject, rules: PartRules, zone: ZoneId): JSONObject {
        task.waitingOn?.let { out.put("waiting_on", it) }
        task.checkAgainEpochMillis?.let { out.put("check_again", dueText(it, zone)) }
        // Most lists have no parts at all, and then there is nothing to ask the rules.
        if (tasks.none { it.linkIds.isNotEmpty() }) return out
        val parts = rules.parts(task.id, tasks)
        if (parts.isNotEmpty()) {
            out.put("parts", JSONArray(parts.map { it.id }))
            if (task.partsInOrder) out.put("parts_in_order", true)
        }
        val wholes = rules.wholes(task.id, tasks)
        if (wholes.isNotEmpty()) out.put("part_of", JSONArray(wholes.map { it.id }))
        if (!task.completed && (parts.isNotEmpty() || wholes.isNotEmpty())) {
            fun title(id: String) = tasks.find { it.id == id }?.title ?: id
            val held = rules.blockers(task.id, tasks).mapNotNull {
                when (it) {
                    is Blocker.OpenPart -> "Open part: ${title(it.id)}"
                    is Blocker.EarlierPart -> "${title(it.id)} comes first in ${title(it.whole)}"
                    // Said by "blocked" and "waiting_on".
                    is Blocker.WaitsFor, is Blocker.WaitingOn -> null
                }
            }
            if (held.isNotEmpty()) out.put("blocked_by", JSONArray(held))
        }
        return out
    }

    private fun JSONObject.given(name: String): Any? = opt(name).takeUnless { it == JSONObject.NULL }

    private fun JSONObject.text(name: String): String? =
        given(name)?.let { requireNotNull(it as? String) { "$name must be text" } }
}

private const val MAX_WAITING = 500

/** What is waited on, as stored; null for nothing. */
internal fun cleanWaiting(text: String): String? =
    text.replace("\u0000", "").trim().take(MAX_WAITING).ifEmpty { null }

/** These tasks with [result] done to them; a refusal is thrown with its reason. */
internal fun List<SyncTask>.applied(result: LinkResult): List<SyncTask> = when (result) {
    is LinkResult.Refused -> throw IllegalArgumentException(result.why)
    is LinkResult.Done -> {
        val changed = result.changed.associateBy { it.id }
        map { changed[it.id] ?: it }
    }
}

/** [tasks] with those of [wanted] made parts of [whole] in that order. */
internal fun orderParts(rules: PartRules, tasks: List<SyncTask>, whole: String, wanted: List<String>): List<SyncTask> {
    val have = tasks.first { it.id == whole }.linkIds.filter { it in wanted }
    // Adding one moves it last, so when those there already lead, only the rest are added.
    val add = if (have == wanted.take(have.size)) wanted.drop(have.size) else wanted
    return add.fold(tasks) { graph, part -> graph.applied(rules.addPart(whole, part, graph)) }
}

/** [tasks] with [wanted] as the parts of [whole], those in [keep] left linked. */
private fun replaceParts(
    rules: PartRules, tasks: List<SyncTask>, whole: String, wanted: List<String>, keep: List<String> = emptyList(),
): List<SyncTask> {
    val known = tasks.mapTo(mutableSetOf()) { it.id }
    wanted.forEach {
        require(it != whole) { "A task cannot be its own part" }
        require(it in known) { "No task $it" }
    }
    val gone = tasks.first { it.id == whole }.linkIds.filter { it in known && it !in wanted && it !in keep }
    val kept = gone.fold(tasks) { graph, part -> graph.applied(rules.removePart(whole, part, graph)) }
    return orderParts(rules, kept, whole, wanted)
}

/** Saves the links that differ between [before] and [after]; whether any did. */
internal fun writeLinks(store: TaskStore, before: List<SyncTask>, after: List<SyncTask>): Boolean {
    val held = before.associateBy { it.id }
    val changed = after.filter { held[it.id] != null && held[it.id] != it }
    changed.forEach { task -> store.update(task.id) { it.withChanges(held.getValue(task.id), task) } }
    return changed.isNotEmpty()
}
