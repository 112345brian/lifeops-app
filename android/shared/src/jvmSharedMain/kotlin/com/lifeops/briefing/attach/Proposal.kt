package com.lifeops.briefing.attach

import com.lifeops.briefing.Learning
import com.lifeops.briefing.MAX_WHY
import com.lifeops.briefing.acceptedTotal
import com.lifeops.briefing.accepting
import com.lifeops.briefing.doneItemsMillis
import com.lifeops.briefing.fitMinutes
import com.lifeops.briefing.isDone
import com.lifeops.briefing.stepMinutes
import com.lifeops.briefing.withTotal
import com.lifeops.briefing.NewStep
import com.lifeops.briefing.STEPS
import com.lifeops.briefing.UNITS
import com.lifeops.briefing.asSteps
import com.lifeops.briefing.asUnits
import com.lifeops.briefing.cleanPart
import com.lifeops.briefing.clipWords
import com.lifeops.briefing.items
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.withItem
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

/*
 * What Claude proposes for a task. Nothing changes until the user accepts it; the
 * result is the ordinary steps or items, so real times correct later estimates.
 */

const val MAX_PROPOSED = 100
private const val MAX_MINUTES = 6000L
private const val MAX_QUESTIONS = 5

/**
 * One node of a draft tree. [minutes] is what is shown and may be edited, 0 for no
 * estimate; [claude] is what was proposed, 0 for a step the user added. [parent] is
 * the [id] of the node it is part of, blank for a direct step of the task. Siblings
 * are in list order.
 */
data class ProposedStep(
    val name: String, val minutes: Long, val why: String = "", val claude: Long = minutes,
    val id: String = "", val parent: String = "",
)

/** The shape of a proposal for the task's total alone: one step, its minutes. */
const val TOTAL = "total"

enum class ProposalState { PENDING, ACCEPTED, REJECTED }

data class Proposal(
    val id: String,
    val task: String,
    val at: Long,
    /** [STEPS], [UNITS] or [TOTAL]. */
    val shape: String,
    val steps: List<ProposedStep>,
    val questions: List<String> = emptyList(),
    /** [signature] of the attachments it was made from. */
    val signature: String = "",
    val state: ProposalState = ProposalState.PENDING,
) {
    val totalMinutes get() = steps.sumOf { it.minutes }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("task", task).put("at", at).put("shape", shape)
        .put("steps", JSONArray(steps.map {
            JSONObject().put("name", it.name).put("why", it.why).put("id", it.id).put("parent", it.parent)
                .also { o -> if (it.minutes > 0) o.put("minutes", it.minutes) }
        }))
        .put("questions", JSONArray(questions)).put("signature", signature).put("state", state.name)

    companion object {
        fun from(o: JSONObject): Proposal? {
            val id = o.optString("id")
            val task = o.optString("task")
            val state = ProposalState.entries.find { it.name == o.optString("state") } ?: return null
            if (id.isBlank() || task.isBlank()) return null
            val shape = o.optString("shape").takeIf { it == UNITS || it == TOTAL } ?: STEPS
            return Proposal(
                id, task, o.optLong("at"), shape, proposedSteps(o.optJSONArray("steps")), questions(o.optJSONArray("questions")),
                o.optString("signature"), state,
            )
        }
    }
}

/**
 * The tree in [array], flattened in reading order. A node's parts are in its own
 * "steps" (a reply) or name it in "parent" (what [Proposal.toJson] stored). A step
 * with no "minutes" has no estimate; one given as none or less is dropped, unless it
 * has parts. At most [MAX_PROPOSED] nodes, however deep.
 */
private fun proposedSteps(array: JSONArray?): List<ProposedStep> {
    val out = mutableListOf<ProposedStep>()
    var next = 0
    fun walk(array: JSONArray?, parent: String) {
        var i = 0
        while (i < (array?.length() ?: 0) && out.size < MAX_PROPOSED) {
            val o = array!!.optJSONObject(i++) ?: continue
            val name = cleanPart(clipWords(cleanLine(o.optString("name"), Int.MAX_VALUE), 40))
            val parts = o.optJSONArray("steps")?.takeIf { it.length() > 0 }
            val estimated = o.has("minutes") && !o.isNull("minutes")
            val minutes = o.optLong("minutes")
            if (name.isEmpty() || (estimated && minutes <= 0 && parts == null)) continue
            val id = o.optString("id").ifEmpty { "n${++next}" }
            out += ProposedStep(
                name, if (minutes <= 0) 0 else stepMinutes(minutes.coerceAtMost(MAX_MINUTES)),
                clipWords(cleanLine(o.optString("why"), Int.MAX_VALUE), MAX_WHY),
                id = id, parent = o.optString("parent").ifEmpty { parent },
            )
            walk(parts, id)
        }
    }
    walk(array, "")
    return out
}

private fun questions(array: JSONArray?): List<String> =
    (0 until (array?.length() ?: 0)).map { cleanLine(array!!.optString(it), 200) }.filter { it.isNotEmpty() }.take(MAX_QUESTIONS)

/**
 * The proposal in Claude's [reply], for [task] only: whatever task the reply names
 * is ignored. Null when there is nothing usable in it.
 */
fun parseProposal(reply: String, task: String, at: Long, signature: String, id: String = UUID.randomUUID().toString()): Proposal? {
    val from = reply.indexOf('{')
    val to = reply.lastIndexOf('}')
    if (from < 0 || to <= from) return null
    val o = try {
        JSONObject(reply.substring(from, to + 1))
    } catch (e: JSONException) {
        return null
    }
    val all = proposedSteps(o.optJSONArray("steps"))
    val questions = questions(o.optJSONArray("questions"))
    // Counted items are flat and each has its time; anything else is a list of steps.
    val shape = if (o.optString("shape") == UNITS && all.none { it.parent.isNotEmpty() }) UNITS else STEPS
    val steps = if (shape == UNITS) all.filter { it.minutes > 0 } else all
    if (steps.isEmpty() && questions.isEmpty()) return null
    return Proposal(id, task, at, shape, steps, questions, signature)
}

/** Claude's answer to "how long in all", or null. */
fun parseEstimate(reply: String, task: String, at: Long, signature: String, id: String = UUID.randomUUID().toString()): Proposal? {
    val from = reply.indexOf('{')
    val to = reply.lastIndexOf('}')
    if (from < 0 || to <= from) return null
    val o = try {
        JSONObject(reply.substring(from, to + 1))
    } catch (e: JSONException) {
        return null
    }
    val minutes = o.optLong("minutes").takeIf { it > 0 } ?: return null
    val step = ProposedStep("Total", stepMinutes(minutes.coerceAtMost(MAX_MINUTES)),
        clipWords(cleanLine(o.optString("why"), Int.MAX_VALUE), MAX_WHY))
    return Proposal(id, task, at, TOTAL, listOf(step), signature = signature)
}

private fun named(steps: List<ProposedStep>) = steps.filter { it.name.isNotBlank() && it.minutes > 0 }.take(MAX_PROPOSED)

/**
 * The minutes each of [kept] gets: its own, or with [keepTotal] a share of the task's
 * total in the same proportions. A step already done keeps its figure.
 */
fun fittedMinutes(task: SyncTask, kept: List<ProposedStep>, keepTotal: Boolean): List<Long> {
    val steps = named(kept)
    if (!keepTotal) return steps.map { stepMinutes(it.minutes) }
    val done = items(task).filter { isDone(it, task) }.associateBy { it.name.lowercase() }
    val open = steps.filter { cleanPart(it.name).lowercase() !in done }
    val left = (acceptedTotal(task) - doneItemsMillis(task)) / 60_000
    val shares = fitMinutes(open.map { it.minutes }, left).iterator()
    return steps.map { step ->
        val finished = done[cleanPart(step.name).lowercase()]
        if (finished == null) shares.next()
        else (finished.userMillis.takeIf { it > 0 }?.div(60_000)) ?: stepMinutes(step.minutes)
    }
}

/**
 * [task] with the steps the user kept, as edited. A number the user changed counts
 * as the user's own; the proposed one is still recorded, so that real times can
 * correct Claude's later estimates.
 */
fun acceptProposal(task: SyncTask, shape: String, kept: List<ProposedStep>, keepTotal: Boolean = false): SyncTask {
    val steps = named(kept)
    require(steps.isNotEmpty()) { "No steps to add" }
    if (shape == TOTAL) {
        val total = stepMinutes(steps.first().minutes) * 60_000
        return withTotal(task, total, Learning(listOf(task)).plan(task)).copy(claudeMillis = total)
    }
    val minutes = fittedMinutes(task, steps, keepTotal)
    val mine = acceptedTotal(task)
    var out = if (shape == UNITS) {
        var units = asUnits(task, steps.size)
        steps.forEachIndexed { index, step ->
            units = units.withItem(
                "${index + 1}", "name" to cleanPart(step.name), "claude" to step.claude * 60_000, "why" to clipWords(step.why, MAX_WHY),
            )
        }
        units
    } else {
        asSteps(task, steps.map { NewStep(it.name, it.claude, it.why) }, byClaude = true)
    }
    // In the order given, which is the order of the steps.
    items(out).zip(minutes).forEach { (item, m) -> out = out.withItem(item.id, "user" to m * 60_000) }
    val sum = minutes.sum() * 60_000
    return out.accepting(if (keepTotal) maxOf(mine, sum) else sum)
}
