package com.lifeops.briefing.rules

import com.lifeops.briefing.Anchor
import com.lifeops.briefing.Routine
import com.lifeops.briefing.RoutineStatus
import com.lifeops.briefing.availability.RoutineGate
import com.lifeops.briefing.availability.WeeklyWindows
import com.lifeops.briefing.isSkipped
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.namesSets
import com.lifeops.briefing.status
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime

data class RuleRoutine(
    val id: String, val title: String, val times: Int, val perDays: Int, val anchor: Anchor,
    /** See [RoutineGate]. */
    val window: String? = null,
    val notBefore: LocalDateTime? = null,
)

/** One thing that happened to a routine; [at] is an ISO local date-time. */
data class RuleEvent(val routine: String, val at: String, val skipped: Boolean = false)

/**
 * Everything a rule may look at. [facts] carries the rest (tasks, calendar
 * events, blocked days, money) as plain JSON, so a new source needs no new
 * engine code. A script reads it all from `input`.
 */
data class RuleInput(
    val now: LocalDateTime,
    val routines: List<RuleRoutine>,
    val history: List<RuleEvent>,
    val facts: JSONObject = JSONObject(),
    /** What earlier `set_state` actions stored. */
    val state: JSONObject = JSONObject(),
    /** Routines that no longer exist, so a script naming one does not fail. */
    val removed: List<RuleRoutine> = emptyList(),
    /** The scheduling hours a routine's window may name. */
    val hours: HourSets = HourSets(),
)

/** [priority] is 0 unless a script sets it; higher sorts first. */
data class RuleState(
    val due: Boolean,
    val skipped: Boolean,
    val next: LocalDate? = null,
    val label: String? = null,
    val priority: Int = 0,
    val window: String? = null,
    val notBefore: LocalDateTime? = null,
    /** False while it cannot be seen or ticked; [due] is then false too. */
    val open: Boolean = true,
) {
    fun gate(sets: HourSets): RoutineGate = RoutineGate(window, notBefore, sets)
}

data class RuleNudge(val key: String, val text: String)

/** Something a rule asks for. The app decides whether and how to do it; [key] stops it happening twice. */
data class RuleAction(val key: String, val type: String, val args: JSONObject)

/** [error] is set when the script could not be used; [states] are then the built-in ones. */
data class RuleOutput(
    val states: Map<String, RuleState>,
    val nudges: List<RuleNudge> = emptyList(),
    val actions: List<RuleAction> = emptyList(),
    val error: String? = null,
)

/** A language adapter: runs [script] against [input] (JSON) and returns its answer as JSON. */
fun interface ScriptRuntime {
    suspend fun run(script: String, input: String): String
}

private val ACTION_TYPES = setOf("create_task", "update_task", "delete_task", "notify", "set_state")
private const val MAX_NUDGES = 20
private const val MAX_ACTIONS = 50

/** Built-in cadences first; a script may then override any routine and add nudges and actions. */
class RuleEngine(private val runtime: ScriptRuntime) {

    suspend fun evaluate(input: RuleInput, script: String? = null): RuleOutput {
        val builtin = builtinStates(input)
        if (script.isNullOrBlank()) return RuleOutput(builtin)
        return try {
            merge(input, builtin, JSONObject(runtime.run(script, encode(input, builtin))))
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            RuleOutput(builtin, error = e.message ?: e.javaClass.simpleName)
        }
    }

    private fun builtinStates(input: RuleInput): Map<String, RuleState> = input.routines.associate { r ->
        val gate = RoutineGate(r.window, r.notBefore, input.hours)
        r.id to gated(input, r, gate, RuleState(due = false, skipped = false, window = r.window, notBefore = r.notBefore))
    }

    /** What the history says about [r] under [gate]. A windowed routine is due
     * whenever its window is open and nothing has answered it yet. */
    private fun gated(input: RuleInput, r: RuleRoutine, gate: RoutineGate, base: RuleState): RuleState {
        val mine = input.history.filter { it.routine == r.id }
        val done = mine.filterNot { it.skipped }.map { it.at }.filter(::isTime)
        val skips = mine.filter { it.skipped }.map { it.at }
        val result = status(Routine(r.id, r.times, r.perDays, r.anchor), done, input.now)
        val open = gate.openAt(input.now)
        val skipped = if (gate.windowed) {
            gate.answered(skips, input.now)
        } else {
            isSkipped(r.times, r.perDays, skips, done, input.now)
        }
        val due = open && !skipped && if (gate.windowed) !gate.answered(done, input.now) else result.due
        val next = if (gate.windowed) {
            gate.opensAt(input.now)?.toLocalDate()
        } else {
            (result as? RoutineStatus.SinceLast)?.let {
                done.maxOfOrNull { at -> LocalDateTime.parse(at).toLocalDate() }?.plusDays(r.perDays.toLong())
            }
        }
        return base.copy(due = due, skipped = skipped, next = next, open = open)
    }

    private fun isTime(value: String) = runCatching { LocalDateTime.parse(value) }.isSuccess

    private fun encode(input: RuleInput, builtin: Map<String, RuleState>): String = JSONObject()
        .put("now", input.now.toString())
        .put("today", input.now.toLocalDate().toString())
        .put("routines", JSONArray(input.routines.map { r ->
            val state = builtin.getValue(r.id)
            JSONObject().put("id", r.id).put("title", r.title).put("times", r.times).put("perDays", r.perDays)
                .put("anchor", r.anchor.name.lowercase()).put("due", state.due).put("skipped", state.skipped)
                .put("next", state.next?.toString() ?: JSONObject.NULL)
                .put("window", r.window ?: JSONObject.NULL)
                .put("notBefore", r.notBefore?.toString() ?: JSONObject.NULL)
                .put("open", state.open)
        }))
        .put("history", JSONArray(input.history.map {
            JSONObject().put("routine", it.routine).put("at", it.at).put("kind", if (it.skipped) "skip" else "done")
        }))
        .put("removed", JSONArray(input.removed.map { r ->
            JSONObject().put("id", r.id).put("title", r.title).put("times", r.times).put("perDays", r.perDays)
                .put("anchor", r.anchor.name.lowercase())
        }))
        .put("facts", input.facts)
        .put("state", input.state)
        .toString()

    private fun merge(input: RuleInput, builtin: Map<String, RuleState>, answer: JSONObject): RuleOutput {
        val states = builtin.toMutableMap()
        val overrides = answer.optJSONObject("routines")
        overrides?.keys()?.forEach { id ->
            val base = states[id] ?: return@forEach
            val o = overrides.getJSONObject(id)
            // JavaScript clears with null, Lua with false.
            fun changed(name: String): String? = (o.opt(name) as? String)?.takeIf { it.isNotBlank() }
            var window = base.window
            var notBefore = base.notBefore
            if (o.has("window")) {
                window = changed("window")?.also { if (!namesSets(it)) WeeklyWindows.parse(it) }
            }
            if (o.has("notBefore")) {
                notBefore = changed("notBefore")?.let {
                    requireNotNull(RoutineGate.parseTime(it)) { "not_before must look like 2027-01-04 18:00" }
                }
            }
            var next = base.copy(window = window, notBefore = notBefore)
            // A new window or date changes what the history means.
            if (window != base.window || notBefore != base.notBefore) {
                next = gated(input, input.routines.first { it.id == id }, next.gate(input.hours), next)
            }
            next = next.copy(
                due = if (o.has("due")) o.getBoolean("due") else next.due,
                skipped = if (o.has("skipped")) o.getBoolean("skipped") else next.skipped,
                next = if (o.has("next")) o.text("next")?.let(LocalDate::parse) else next.next,
                label = o.text("label")?.take(40),
                priority = o.optInt("priority", base.priority),
            )
            // No script can make a closed routine due.
            states[id] = if (next.open) next else next.copy(due = false)
        }
        val nudges = answer.objects("nudges").mapNotNull { n ->
            val key = n.text("key") ?: return@mapNotNull null
            val text = n.text("text") ?: return@mapNotNull null
            RuleNudge(key, text.take(200))
        }.distinctBy { it.key }.take(MAX_NUDGES)
        val actions = answer.objects("actions").mapNotNull { a ->
            val key = a.text("key") ?: return@mapNotNull null
            val type = a.text("type")?.takeIf { it in ACTION_TYPES } ?: return@mapNotNull null
            RuleAction(key, type, a.optJSONObject("args") ?: JSONObject())
        }.distinctBy { it.key }.take(MAX_ACTIONS)
        return RuleOutput(states, nudges, actions)
    }

    private fun JSONObject.text(name: String): String? =
        if (isNull(name)) null else optString(name).takeIf { it.isNotBlank() }

    private fun JSONObject.objects(name: String): List<JSONObject> {
        val array = optJSONArray(name) ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    }
}
