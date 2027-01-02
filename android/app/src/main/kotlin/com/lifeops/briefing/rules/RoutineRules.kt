package com.lifeops.briefing.rules

import com.lifeops.briefing.routines.allHistory
import com.lifeops.briefing.routines.routines
import com.lifeops.briefing.tasks.openPartsQuestion
import com.lifeops.briefing.PartsAutomations
import com.lifeops.briefing.toSync
import com.lifeops.briefing.TaskCompletion
import com.lifeops.briefing.TaskDeletion
import com.lifeops.briefing.availability.RoutineGate
import com.lifeops.briefing.data.isAvailable
import com.lifeops.briefing.data.ownedWaiting
import com.lifeops.briefing.routinesWithDefaults
import com.lifeops.briefing.data.supersededRemoteIds
import android.content.Context
import android.util.Log
import com.lifeops.briefing.Anchor
import com.lifeops.briefing.computeGymPlanRespectingBlocks
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.GymAction
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.GymRing
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.data.SnapshotRule
import com.lifeops.briefing.data.toIsoLocalDateTime
import com.lifeops.briefing.withDue
import com.lifeops.briefing.GYM_SKIPPED
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import com.lifeops.briefing.data.hourSets
import com.lifeops.briefing.scheduling.HourSets
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import com.lifeops.briefing.routines.RoutineView
import com.lifeops.briefing.routines.RoutineLog
import com.lifeops.briefing.TodayRepository
import com.lifeops.briefing.postRuleNotification

private const val HISTORY_DAYS = 400L

/** What the script changed about the routines, and what it wants said. Empty without a script. */
data class RuledRoutines(
    val states: Map<String, RuleState> = emptyMap(),
    val builtin: Map<String, RuleState> = emptyMap(),
    val nudges: List<String> = emptyList(),
    /** Routines outside their window or before their start date. */
    val closed: Set<String> = emptySet(),
    /** The scheduling hours a routine's window may name. */
    val hours: HourSets = HourSets(),
) {
    private fun changed(id: String): RuleState? = states[id]?.takeIf { it != builtin[id] }

    /** Routines the script says to stop asking about. */
    val silenced: Set<String> get() = states.keys.filter { changed(it)?.due == false }.toSet() + closed

    fun apply(view: RoutineView): RoutineView {
        val state = changed(view.routine.id) ?: return view
        return view.copy(
            gate = state.gate(hours),
            // A skip keeps the underlying "due", as the built-in rules show it.
            status = view.status.withDue(state.due || (state.skipped && view.status.due)),
            skipped = state.skipped,
            skippedOn = view.skippedOn.takeIf { state.skipped },
            label = state.label,
            priority = state.priority,
            next = state.next.takeIf { it != builtin[view.routine.id]?.next },
        )
    }

    fun apply(ring: GymRing): GymRing {
        val state = changed("gym") ?: return ring
        return ring.copy(
            color = when {
                state.skipped -> GYM_SKIPPED
                !state.due -> "green"
                !ring.todayDone && (ring.color == "green" || ring.color == GYM_SKIPPED) -> "yellow"
                else -> ring.color
            },
        )
    }

    /** The script's own words for routine state, by routine id. */
    fun labels(): Map<String, String> =
        states.keys.mapNotNull { id -> changed(id)?.label?.takeIf { it.isNotBlank() }?.let { id to it } }.toMap()

    fun forSnapshot(): Map<String, SnapshotRule> = states.keys.mapNotNull { id ->
        changed(id)?.let {
            val next = it.next?.takeIf { next -> next != builtin[id]?.next }?.toString()
            id to SnapshotRule(it.due, it.skipped, it.label, next, it.priority)
        }
    }.toMap()
}

/** What the Rules screen's Test button shows. */
data class RulePreview(
    val routines: List<Pair<String, String>>,
    val nudges: List<String>,
    val actions: List<String>,
    val error: String?,
)

internal const val RULES_NOT_RUNNING = "Your rule script is not JavaScript, so it is not running: see Settings > Rules"

/**
 * Runs the stored script against this phone's data. Script actions never leave
 * this object: [tick] carries them out, and everything else only reads.
 */
object RoutineRules {
    private val engine = RuleEngine(JavaScriptRuntime())
    private val actionLock = Mutex()

    /** Keeps a tick from acting while [block] changes what it reads. */
    internal suspend fun <T> withoutActions(block: suspend () -> T): T = actionLock.withLock { block() }

    /** Routines as screens show them, with the script's nudges. */
    suspend fun load(
        context: Context,
        db: LifeOpsDatabase = LifeOpsDatabase.getInstance(context),
        now: LocalDateTime = LocalDateTime.now(),
        engine: RuleEngine = this.engine,
    ): Pair<List<RoutineView>, List<String>> {
        val (views, ruled) = loadRuled(context, db, now, engine)
        return views to ruled.nudges
    }

    /** [load], with the script's whole answer. */
    suspend fun loadRuled(
        context: Context,
        db: LifeOpsDatabase = LifeOpsDatabase.getInstance(context),
        now: LocalDateTime = LocalDateTime.now(),
        engine: RuleEngine = this.engine,
    ): Pair<List<RoutineView>, RuledRoutines> {
        val views = RoutineLog.load(db, now)
        val ruled = current(context, db, now, engine)
        return views.map(ruled::apply).sortedWith(RoutineLog.order(now.toLocalDate())) to ruled
    }

    /** The script's answer now, without carrying out anything. Never throws. */
    suspend fun current(
        context: Context,
        db: LifeOpsDatabase,
        now: LocalDateTime,
        engine: RuleEngine = this.engine,
    ): RuledRoutines = run(context, db, now, engine)?.first ?: unscripted(db, now)

    private suspend fun unscripted(db: LifeOpsDatabase, now: LocalDateTime): RuledRoutines {
        val sets = db.hourSets()
        return RuledRoutines(
            closed = routinesWithDefaults(db).filterNot { RoutineGate.of(it.constraintsJson, sets).openAt(now) }
                .map { it.id }.toSet(),
            hours = sets,
        )
    }

    /** The compute tick's run: the answer, with its actions carried out. Never throws. */
    suspend fun tick(
        context: Context,
        db: LifeOpsDatabase,
        now: LocalDateTime,
        engine: RuleEngine = this.engine,
        notify: (String, String, String) -> Boolean = { key, title, text -> postRuleNotification(context, key, title, text) },
    ): RuledRoutines = actionLock.withLock {
        val answer = run(context, db, now, engine)
        // The widget reads these; no script, or a broken one, leaves none.
        RuleStore(context).labels = answer?.first?.labels().orEmpty()
        val (ruled, actions) = answer ?: return@withLock unscripted(db, now)
        try {
            // A script cannot be asked, so it leaves a task with open parts alone.
            suspend fun requireNoOpenParts(id: String) {
                val open = openPartsQuestion(listOf(id), db.ownedTaskDao().getAll().map { it.toSync() })
                require(open == null) { open.orEmpty() }
            }
            RuleActions(db, RuleStore(context), notify, { id, done ->
                if (done) requireNoOpenParts(id)
                TaskCompletion.set(context, db, id, done)
            }) { id ->
                requireNoOpenParts(id)
                TaskDeletion.delete(context, db, id)
            }
                .run(actions, now)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("RoutineRules", "rule actions failed", e)
        }
        ruled
    // After the actions, with or without a script, so it sees what they changed.
    }.also { PartsAutomations.run(context, db, now.atZone(ZoneId.systemDefault()).toInstant()) }

    /** Tries [script] without saving it or carrying out anything. */
    suspend fun preview(
        context: Context,
        db: LifeOpsDatabase,
        script: String,
        now: LocalDateTime = LocalDateTime.now(),
        engine: RuleEngine = this.engine,
    ): RulePreview {
        val input = input(context, db, now)
        val out = engine.evaluate(input, script)
        return RulePreview(
            routines = input.routines.map { r ->
                val s = out.states.getValue(r.id)
                val words = listOfNotNull(
                    s.label ?: if (s.skipped) "Skipped" else if (s.due) "Due" else "On track",
                    s.next?.let { "next $it" },
                    s.priority.takeIf { it != 0 }?.let { "priority $it" },
                )
                r.title to words.joinToString(" · ")
            },
            nudges = out.nudges.map { it.text },
            actions = out.actions.map { "${it.type} ${it.key}" },
            error = out.error,
        )
    }

    private suspend fun run(
        context: Context,
        db: LifeOpsDatabase,
        now: LocalDateTime,
        engine: RuleEngine,
    ): Pair<RuledRoutines, List<RuleAction>>? {
        val store = RuleStore(context)
        val script = store.script ?: return null
        return try {
            val input = input(context, db, now)
            val builtin = engine.evaluate(input).states
            val out = engine.evaluate(input, script)
            store.error = out.error
            // A script left from before JavaScript must not just stop: Today says so.
            val broken = listOfNotNull(RULES_NOT_RUNNING.takeIf { out.error != null && !isJavaScript(script) })
            RuledRoutines(
                out.states, builtin, broken + out.nudges.map { it.text },
                closed = input.routines.filterNot { out.states[it.id]?.gate(input.hours)?.openAt(now) ?: true }
                    .map { it.id }.toSet(),
                hours = input.hours,
            ) to out.actions
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("RoutineRules", "could not run the rule script", e)
            store.error = e.message ?: e.javaClass.simpleName
            null
        }
    }

    internal suspend fun input(context: Context, db: LifeOpsDatabase, now: LocalDateTime): RuleInput {
        val (off, routines) = db.routines().partition { it.off }
        val since = now.minusDays(HISTORY_DAYS).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val history = db.allHistory().filter { it.timestampEpochMillis >= since }.sortedBy { it.timestampEpochMillis }.map {
            RuleEvent(it.domain.removeSuffix("_skip"), it.toIsoLocalDateTime(), skipped = it.domain.endsWith("_skip"))
        }
        val store = RuleStore(context)
        val sets = db.hourSets()
        return RuleInput(
            now = now,
            routines = routines.map {
                val anchor = if (it.anchor == RoutineEntity.ANCHOR_SINCE_LAST) Anchor.SINCE_LAST else Anchor.WINDOW
                val gate = RoutineGate.of(it.constraintsJson, sets)
                RuleRoutine(it.id, it.title, it.timesPerWindow, it.perDays, anchor, gate.window, gate.notBefore)
            },
            history = history,
            // A switched-off routine answers to its name like a removed one, so a script naming it still runs.
            removed = store.removed.filter { gone -> (routines + off).none { it.id == gone.id } } + off.map {
                val anchor = if (it.anchor == RoutineEntity.ANCHOR_SINCE_LAST) Anchor.SINCE_LAST else Anchor.WINDOW
                RuleRoutine(it.id, it.title, it.timesPerWindow, it.perDays, anchor)
            },
            facts = facts(context, db, now, routines, store),
            state = store.state,
            hours = sets,
        )
    }

    private suspend fun facts(
        context: Context,
        db: LifeOpsDatabase,
        now: LocalDateTime,
        routines: List<RoutineEntity>,
        store: RuleStore,
    ): JSONObject {
        val today = now.toLocalDate().toString()
        val fetched = store.fetched
        fun list(name: String): List<JSONObject> {
            val array = fetched.optJSONArray(name) ?: return emptyList()
            return (0 until array.length()).map { array.getJSONObject(it) }
        }
        val owned = db.ownedTaskDao().getAll()
        val superseded = supersededRemoteIds(owned)
        val waiting = ownedWaiting(owned)
        val local = owned.filter { it.completed || it.isAvailable(now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), waiting) }.map {
            JSONObject().put("id", it.id).put("title", it.title).put("due", it.deadlineEpochMillis?.let(::day))
                .put("minutes", it.estimatedDurationMillis / 60_000).put("done", it.completed)
                .put("priority", it.priority).put("local", it.sourceProvider == null)
        }
        val constraints = JSONObject()
        routines.forEach { r ->
            r.constraintsJson?.let { runCatching { JSONObject(it) }.getOrNull() }?.let { constraints.put(r.id, it) }
        }
        val gym = computeGymPlanRespectingBlocks(db, now, busyEvenings = PhoneCalendar.gymEvenings(context, now.toLocalDate()))
        // What was last worked out: money, sleep, weather, coursework.
        val briefing = try {
            TodayRepository.load(context).briefing
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            BriefingState.empty()
        }
        val balances = JSONObject()
        briefing.ynabCategoryBalances.forEach { balances.put(it.name, it.dollars) }
        val json = JSONObject()
            .put("blockedDays", JSONArray(db.blockedDayDao().getAll().map { it.date }))
            .put("events", JSONArray(
                PhoneCalendar.addToRules(context, list("events").filter { it.optString("date") >= today }, now.toLocalDate()),
            ))
            .put("tasks", JSONArray(local + list("tasks").filterNot { it.optString("id") in superseded }))
            .put("constraints", constraints)
            .put(
                "gym",
                JSONObject()
                    .put("plannedDays", JSONArray(gym.actions.filterIsInstance<GymAction.Create>().map { it.date.toString() }))
                    .put("alert", gym.alert.text),
            )
            .put("money", briefing.discretionaryDollars ?: JSONObject.NULL)
            .put("categories", balances)
            .put("sleepMinutes", briefing.sleepMinutes ?: JSONObject.NULL)
            .put("temperatureF", briefing.temperatureF ?: JSONObject.NULL)
            .put("weather", briefing.weatherCondition ?: JSONObject.NULL)
            .put("courseworkHours", briefing.courseworkHoursNext7d ?: JSONObject.NULL)
        return addPartsFacts(json, owned.map { it.toSync() }, now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
    }

    private fun day(epochMillis: Long): String =
        java.time.Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDate().toString()
}
