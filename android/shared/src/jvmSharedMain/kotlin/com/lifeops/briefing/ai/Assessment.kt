package com.lifeops.briefing.ai

import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.partIds
import com.lifeops.briefing.tasks.subtaskWholes
import org.json.JSONException
import org.json.JSONObject

/*
 * Why an AI broke a task down or sized it as it did, kept with the task so that a
 * later request need not read the sources again. It belongs to the whole: a part
 * reaches it through its whole and holds no copy.
 */

/** The longest assessment kept; a longer one is cut. */
const val ASSESSMENT_MAX = 1500

/** How many covered sources are remembered, the latest of them. */
private const val MAX_SEEN = 50

data class Assessment(
    val text: String,
    /** Sources the assessment covers, each to the SHA-256 of the bytes the AI read. */
    val seen: Map<String, String> = emptyMap(),
) {
    /** Whether [source] was read as it is now. */
    fun covers(source: String, sha: String): Boolean = seen[source] == sha
}

/** Its own lines, no other control characters, [ASSESSMENT_MAX] at most. */
fun cleanAssessment(text: String): String {
    val clean = text.replace("\r\n", "\n").filter { it == '\n' || !it.isISOControl() }.trim().take(ASSESSMENT_MAX)
    return (if (clean.lastOrNull()?.isHighSurrogate() == true) clean.dropLast(1) else clean).trim()
}

/** This task's own, null when there is none. See [assessmentOf] for the one that applies. */
val SyncTask.ownAssessment: Assessment?
    get() = assessment?.let { json ->
        try {
            val o = JSONObject(json)
            val text = cleanAssessment(o.optString("text"))
            val seen = o.optJSONObject("seen")
            Assessment(text, seen?.keys()?.asSequence()?.associateWith { seen.optString(it) }.orEmpty())
                .takeIf { text.isNotEmpty() }
        } catch (e: JSONException) {
            null
        }
    }

/** Blank [text] clears it, and with it what it covered. */
fun SyncTask.withAssessment(text: String, seen: Map<String, String> = ownAssessment?.seen.orEmpty()): SyncTask {
    val clean = cleanAssessment(text)
    if (clean.isEmpty()) return copy(assessment = null)
    val kept = JSONObject()
    seen.entries.toList().takeLast(MAX_SEEN).forEach { kept.put(it.key, it.value) }
    return copy(assessment = JSONObject().put("text", clean).put("seen", kept).toString())
}

/** [task] and what it is a part or a step of, nearest first; the last is the whole. */
private fun upwards(task: SyncTask, tasks: List<SyncTask>): List<SyncTask> {
    val byId = tasks.associateBy { it.id }
    val wholes = mutableMapOf<String, MutableList<String>>()
    tasks.sortedBy { it.id }.forEach { t -> t.partIds.forEach { wholes.getOrPut(it) { mutableListOf() }.add(t.id) } }
    val found = linkedMapOf(task.id to task)
    val todo = ArrayDeque(listOf(task.id))
    while (todo.isNotEmpty()) {
        val id = todo.removeFirst()
        (wholes[id].orEmpty() + subtaskWholes(id, tasks)).forEach { up ->
            val whole = byId[up] ?: return@forEach
            if (found.putIfAbsent(up, whole) == null) todo.add(up)
        }
    }
    return found.values.toList()
}

/** The whole an assessment of [task] is written to; [task] itself when it is no part. */
fun wholeOf(task: SyncTask, tasks: List<SyncTask>): SyncTask = upwards(task, tasks).last()

/** The task holding the assessment that applies to [task], the furthest up that has one. */
fun assessmentHolder(task: SyncTask, tasks: List<SyncTask>): SyncTask? =
    upwards(task, tasks).lastOrNull { it.ownAssessment != null }

fun assessmentOf(task: SyncTask, tasks: List<SyncTask>): Assessment? = assessmentHolder(task, tasks)?.ownAssessment

private val TRAILER = Regex("(?m)^[ \\t>*_#]*ASSESSMENT (T\\d{1,3})[ \\t*_]*:[ \\t*_]*")

/** A reply without its "ASSESSMENT T1:" sections, and each of those by its handle. */
fun splitAssessments(reply: String): Pair<String, Map<String, String>> {
    val marks = TRAILER.findAll(reply).toList()
    if (marks.isEmpty()) return reply to emptyMap()
    val found = marks.mapIndexed { i, mark ->
        val end = marks.getOrNull(i + 1)?.range?.first ?: reply.length
        mark.groupValues[1] to cleanAssessment(reply.substring(mark.range.last + 1, end))
    }.filter { it.second.isNotEmpty() }.toMap()
    return reply.substring(0, marks.first().range.first).trim() to found
}

/** What a breakdown reply says besides its proposal: the assessment ("" for none) and
 * the numbers of the files it read. */
fun breakdownAssessment(reply: String): Pair<String, Set<Int>> {
    val none = "" to emptySet<Int>()
    val from = reply.indexOf('{')
    val to = reply.lastIndexOf('}')
    if (from < 0 || to <= from) return none
    val o = try {
        JSONObject(reply.substring(from, to + 1))
    } catch (e: JSONException) {
        return none
    }
    val read = o.optJSONArray("read")
    return cleanAssessment((o.opt("assessment") as? String).orEmpty()) to
        (0 until (read?.length() ?: 0)).map { read!!.optInt(it) }.toSet()
}
