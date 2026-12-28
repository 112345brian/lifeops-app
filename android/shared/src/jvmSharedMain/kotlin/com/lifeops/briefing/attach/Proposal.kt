package com.lifeops.briefing.attach

import com.lifeops.briefing.MAX_WHY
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

/** [minutes] is what is shown and may be edited; [claude] is what was proposed, 0 for a step the user added. */
data class ProposedStep(val name: String, val minutes: Long, val why: String = "", val claude: Long = minutes)

enum class ProposalState { PENDING, ACCEPTED, REJECTED }

data class Proposal(
    val id: String,
    val task: String,
    val at: Long,
    /** [STEPS] or [UNITS]. */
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
            JSONObject().put("name", it.name).put("minutes", it.minutes).put("why", it.why)
        }))
        .put("questions", JSONArray(questions)).put("signature", signature).put("state", state.name)

    companion object {
        fun from(o: JSONObject): Proposal? {
            val id = o.optString("id")
            val task = o.optString("task")
            val state = ProposalState.entries.find { it.name == o.optString("state") } ?: return null
            if (id.isBlank() || task.isBlank()) return null
            val shape = if (o.optString("shape") == UNITS) UNITS else STEPS
            return Proposal(
                id, task, o.optLong("at"), shape, proposedSteps(o.optJSONArray("steps")), questions(o.optJSONArray("questions")),
                o.optString("signature"), state,
            )
        }
    }
}

private fun proposedSteps(array: JSONArray?): List<ProposedStep> = (0 until (array?.length() ?: 0)).mapNotNull { i ->
    val o = array!!.optJSONObject(i) ?: return@mapNotNull null
    val name = cleanPart(clipWords(cleanLine(o.optString("name"), Int.MAX_VALUE), 40))
    val minutes = o.optLong("minutes")
    if (name.isEmpty() || minutes <= 0) null
    else ProposedStep(name, minutes.coerceAtMost(MAX_MINUTES), clipWords(cleanLine(o.optString("why"), Int.MAX_VALUE), MAX_WHY))
}.take(MAX_PROPOSED)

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
    val steps = proposedSteps(o.optJSONArray("steps"))
    val questions = questions(o.optJSONArray("questions"))
    if (steps.isEmpty() && questions.isEmpty()) return null
    val shape = if (o.optString("shape") == UNITS) UNITS else STEPS
    return Proposal(id, task, at, shape, steps, questions, signature)
}

/**
 * [task] with the steps the user kept, as edited. A number the user changed counts
 * as the user's own; the proposed one is still recorded, so that real times can
 * correct Claude's later estimates.
 */
fun acceptProposal(task: SyncTask, shape: String, kept: List<ProposedStep>): SyncTask {
    val steps = kept.filter { it.name.isNotBlank() && it.minutes > 0 }.take(MAX_PROPOSED)
    require(steps.isNotEmpty()) { "No steps to add" }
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
    items(out).zip(steps).forEach { (item, step) ->
        if (step.minutes != step.claude) out = out.withItem(item.id, "user" to step.minutes * 60_000)
    }
    return out
}
