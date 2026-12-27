package com.lifeops.briefing

import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.data.PhoneCalendar
import java.time.LocalDate
import android.content.Context
import android.util.Log
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.lifeops.briefing.data.toIsoLocalDateTime
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.GymRing
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.TaskCacheEntity
import com.lifeops.briefing.data.TodayEvent
import com.lifeops.briefing.data.shortOfTime
import com.lifeops.briefing.data.undatedDue
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.data.toRoutine
import com.lifeops.briefing.data.withOwnedTasks
import com.lifeops.briefing.rules.RoutineRules
import com.lifeops.briefing.rules.RuleStore
import com.lifeops.briefing.rules.RuledRoutines
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import com.lifeops.briefing.data.AttentionReason as UiAttentionReason

/**
 * The real on-device compute tick this whole migration has been building
 * toward -- see docs/lifeops_capability_todo.md's "actual bottleneck" note:
 * every engine port (Routine/YnabEngine/GymSchedule/ChoreSchedule/
 * SocialSchedule/DeadlineRisk/Attention) plus the Room persistence layer
 * (RoutineEntity/HistoryEventEntity/TaskCacheEntity) existed, tested, but
 * completely unwired before this file. [LifeOpsComputeWorker] is the
 * WorkManager periodic worker that actually fetches real data
 * ([FlowSavvyClient]), reads/writes it durably (Room), runs the pure engines
 * against it, and folds the result into [Attention]'s deterministic
 * `attention_state`/`attention_reasons` -- replacing the old
 * `NextTasksRefreshWorker`'s direct HTTP fetch-and-parse of the home
 * server's pre-computed `/api/next-tasks`/`/api/briefing` JSON, which is
 * DELETED by this change (see this file's bottom section).
 *
 * ## What this tick actually wires, and what it deliberately does NOT
 *
 * Wired, tested, real:
 * - FlowSavvy fetch (schedule + all incomplete tasks) via [FlowSavvyClient],
 *   abstracted behind [FlowSavvyFetch] purely so tests can supply fixture
 *   JSON without a real network call or a mock HTTP server (this project has
 *   neither OkHttp nor MockWebServer -- see `FlowSavvyClientTest.kt`'s own
 *   kdoc on why its tests exercise the retry policy directly instead).
 * - [TaskCacheDao] as the durable local task cache (upserted every tick),
 *   so "what's outstanding" survives a transient FlowSavvy fetch failure --
 *   the exact gap [TaskCacheEntity]'s kdoc calls out.
 * - Gym: [Routine]/[status] (anchor=WINDOW) fed real [HistoryEventDao] rows
 *   for the "gym" domain, using [RoutineDao]'s persisted target if a "gym"
 *   routine row exists, falling back to `times=4` (routine_store.py's own
 *   default) otherwise.
 * - Social: [SocialSchedule.kt]'s `plan` fed real days-since-last from
 *   [HistoryEventDao] for "partner"/"friends", using persisted [RoutineDao]
 *   rows when present.
 * - Meal: [MealSchedule.kt]'s `planMeal` fed the real last-"meal"-event
 *   timestamp from [HistoryEventDao].
 * - Deadline risk / coursework-at-risk / overdue / due-today: [DeadlineRisk.kt]'s
 *   `atRiskAssignments`/`deadlineCrunchItem`, fed [Assignment]s built from
 *   every fetched incomplete FlowSavvy task's real `dueDateTime`/
 *   `durationMinutes`/`progressMinutes` -- ports `lifeops/briefing_service.py`'s
 *   `build()` overdue/due_today/coursework_at_risk assembly (verified against
 *   that function directly), simplified to run over EVERY incomplete task
 *   rather than `gather.py`'s `LIST_COURSE`-scoped subset (Android has no
 *   equivalent of `config.LIST_COURSE` wired yet) -- a documented, deliberate
 *   scope narrowing, not an oversight.
 * - Money: [Attention]'s money branch fed the real
 *   `discretionaryCurrentDollars` [refreshYnabCategoriesIfConfigured] (already
 *   wired, unchanged by this file) computes from a live YNAB category-balance
 *   read.
 * - [Attention.compute] itself, folding every one of the above into a real
 *   `attention_state`/`attention_reasons`/headline, persisted into
 *   [BriefingState] so [BriefingWidget] renders it exactly like the old
 *   server-pushed value.
 * - **Chore's actual next-occurrence task creation**, via [runChoreCycle]
 *   (`ChoreCycle.kt`) -- a live "completed tasks carrying a `[cycle:Nd]` note
 *   tag" FlowSavvy read plus a `FlowSavvyClient.createTask` WRITE, with its
 *   own dedup-by-processed-id persistence ([ChoreCycleStateEntity]) so a
 *   completion FlowSavvy still reports on a second tick doesn't create a
 *   duplicate next occurrence. See `ChoreCycle.kt`'s own top-level kdoc for
 *   the full write-back path and the one known (Python-source-inherited)
 *   partial-failure gap it flags.
 *
 * Wired since this tick's original version:
 * - **YnabEngine's categorize/approve/hold/cover WRITE actions.** See
 *   `YnabWrite.kt` -- the live "unapproved transactions" YNAB read plus YNAB
 *   PATCH write this file's own comment used to flag as missing.
 *   [runYnabWriteTickIfConfigured] runs self-gated (once/day) alongside
 *   [runWeeklyDigestIfDue] above.
 * - **GymSchedule.kt's full `plan()`** (slot-booking/gym-task creation/
 *   wind-down blocks), via [runGymPlanCycle] (`GymPlanCycle.kt`) -- a real
 *   14-day candidate window (calendar-blocked days from [BlockedDayDao],
 *   real evening/day-after-show/prior-night-blocked flags from fetched
 *   FlowSavvy events, and real deadline-heavy days from this tick's own
 *   fetched incomplete-task load), fed to `plan()`, with its `create`/
 *   wind-down actions applied via [FlowSavvyClient.createTask] (a TASK, not
 *   a calendar event -- verified against `runner.py`'s `run_gym`/
 *   `_logged_create` directly; see `GymPlanCycle.kt`'s own kdoc for the full
 *   trace). Dedup is a live FlowSavvy re-read every tick (already-scheduled
 *   "Gym" tasks feed `plan()`'s own busy-date exclusion; an existing
 *   "Wind down" task is checked before each wind-down create) rather than a
 *   new persisted id-list, since FlowSavvy's own current schedule is already
 *   the authoritative source of "was this already booked" -- see
 *   `GymPlanCycle.kt`'s top-level kdoc for why no new Room entity was added.
 *   Gym's WINDOW-adherence math ([computeGymRing], below) is UNCHANGED by
 *   this and still reused directly for the widget/attention 7-day-count
 *   surfaces, which don't need a booked slot, just a count.
 *
 * Wired since the on-device SystemHealth design landed:
 * - **`SystemHealth`** -- see `OnDeviceSystemHealth.kt`'s top-level kdoc for
 *   the full design (per-data-source "last successful sync" freshness,
 *   deliberately NOT a literal port of the server's "automation process
 *   health" concept, which has no on-device equivalent). Computed via
 *   [computeOnDeviceSystemHealth] BEFORE this tick's own FlowSavvy fetch
 *   below, and threaded into [runComputeTick]'s `systemHealth` parameter,
 *   which feeds [Attention.compute]'s `system` argument.
 *
 * ## FlowSavvy config
 *
 * Reads `WidgetConfigStore.getFlowSavvyBaseUrl`/`getFlowSavvyToken` -- if
 * either is unconfigured, `doWork` skips only the FlowSavvy-DEPENDENT work
 * (chore next-occurrence write-back, gym-plan booking, and the coursework/
 * task facts that need a real FlowSavvy task list), via [EmptyFlowSavvyFetch]
 * (see its own kdoc for the full "why," including the live-device bug this
 * fixes: a prior version of this file `Result.success()`'d out of `doWork`
 * BEFORE ever calling [runComputeTick]/[applyComputeTickResult] here, which
 * left BRIEFING_JSON stuck on whatever was last persisted -- including
 * possibly-ancient/foreign-shaped data -- forever un-regenerated). The tick
 * still runs and still writes a real (if narrower) attention/briefing state
 * from every local-only fact source (gym/social/meal/money/system health).
 * Set from the Settings screen (base URL + token fields alongside the
 * panel/YNAB/Anthropic ones) or via
 * `WidgetConfigStore.importFlowSavvyConfigFileIfPresent`'s sideload path,
 * mirroring the existing YNAB_TOKEN import mechanism.
 */

// ---------------------------------------------------------------------
// FlowSavvy fetch -- a small seam so the compute logic below is testable
// with fixture JSON, without a real network call or a mock HTTP server.
// ---------------------------------------------------------------------

/** Ports the [Assignment] shape `gather.py`'s `homework_input`/
 * `deadline_input` build from a raw FlowSavvy task dict -- see this file's
 * top-level kdoc for the deliberate "every incomplete task, not just
 * LIST_COURSE" scope narrowing versus the Python source's two separate
 * course-scoped/all-tasks functions. */
internal fun assignmentsFromTasks(tasks: List<RawTaskItem>, now: LocalDateTime): List<Assignment> =
    tasks.mapNotNull { t ->
        val due = t.dueDateTime ?: return@mapNotNull null
        val dueDt = try {
            LocalDateTime.parse(due)
        } catch (e: Exception) {
            return@mapNotNull null
        }
        val hours = Duration.between(now, dueDt).toMinutes() / 60.0
        // Matches homework_input's own semester-ish staleness bound (skip
        // anything abandoned so long ago it can't still be actionable).
        if (hours < -24 * 120) return@mapNotNull null
        val dur = (t.durationMinutes ?: 0).toDouble()
        val prog = (t.progressMinutes ?: 0).toDouble()
        val starts = t.earliestDateTime?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }
        Assignment(
            startsInHours = starts?.let { Duration.between(now, it).toMinutes() / 60.0 },
            priority = t.priority,
            hours = t.hours,
            list = t.list,
            bufferMinutes = t.bufferMinutes,
            id = t.id,
            after = t.after,
            title = t.title ?: "",
            dueInHours = hours,
            dueInDays = hours / 24.0,
            remainingMin = maxOf(0.0, dur - prog),
            progress = prog,
        )
    }

/** Ports `briefing_service.py`'s `build()` overdue-list comprehension
 * exactly: `due_in_h < 0 and remaining_min > 0`. */
internal fun overdueItemsFrom(assignments: List<Assignment>): List<OverdueItem> =
    assignments.filter { (it.dueInHours ?: 0.0) < 0 && (it.remainingMin ?: 0.0) > 0 }
        .map { OverdueItem(title = it.title, dueInHours = it.dueInHours ?: 0.0, due = null) }

/** Ports `briefing_service.py`'s `due_today` comprehension exactly:
 * `0 <= due_in_h <= 24`. */
internal fun dueTodayTitles(assignments: List<Assignment>): List<String> =
    assignments.filter { (it.dueInHours ?: 1e9) in 0.0..24.0 }.map { it.title ?: "" }

/** Ports `briefing_service.py`'s `coursework_at_risk` assembly: the
 * heavy-plus-soon items ([atRiskAssignments]) plus the single earliest
 * binding deadline-crunch item ([deadlineCrunchItem]), title-deduplicated
 * (the Python source appends the crunch item to the same list without
 * deduplication, but a crunch item is very often ALSO one of the
 * heavy-plus-soon items -- deduplicating here avoids a double-counted
 * reason in a UI surface, whereas the Python source's `at_risk_items`
 * feeds risk_tracking, not straight into a UI list). */
internal fun courseworkAtRiskTitles(assignments: List<Assignment>): List<String> {
    val heavy = atRiskAssignments(assignments).map { it.title ?: "" }
    val crunch = deadlineCrunchItem(assignments)?.title
    return (heavy + listOfNotNull(crunch)).distinct()
}

/** Ports `briefing_service.py`'s `load_7d_h` exactly: total remaining
 * minutes across every assignment due within 7 days, in hours. */
internal fun courseworkHoursNext7d(assignments: List<Assignment>): Double =
    assignments.filter { (it.dueInDays ?: 99.0) <= 7.0 }.sumOf { it.remainingMin ?: 0.0 } / 60.0

/** Gym adherence: real [HistoryEventDao] rows for the "gym" domain, fed
 * through [Routine]/[status] (anchor=WINDOW) -- the same shared primitive
 * `GymSchedule.kt`'s own `gymRoutine()` wraps, reused directly here since
 * the widget/attention surfaces only need "how many times in the last 7
 * days," not a booked calendar slot (see this file's top-level kdoc). Uses
 * the persisted "gym" [RoutineEntity] row's target when one exists,
 * falling back to `routine_store.py`'s own default (`times=4`) otherwise. */
internal suspend fun computeGymRing(db: LifeOpsDatabase, now: LocalDateTime): GymRing {
    val persistedGym = db.routineDao().getById("gym")
    val target = persistedGym?.timesPerWindow ?: GYM_DEFAULT_TARGET
    val timestamps = db.historyEventDao().getTimestampsIsoForDomain("gym")
    // Anchor/perDays are pinned to WINDOW/7 here regardless of what a
    // persisted "gym" RoutineEntity's own anchor field says -- gym's ring is
    // inherently a WINDOW computation (see GymSchedule.kt's own gymRoutine()),
    // and trusting an arbitrary persisted anchor value would risk an
    // unrepresentable RoutineStatus.SinceLast result here. Only the target
    // count is taken from the persisted row.
    val routine = gymRingRoutine(target)
    val gymStatus = status(routine, timestamps, now) as RoutineStatus.Window
    val todayDone = timestamps.any { runCatching { LocalDateTime.parse(it).toLocalDate() }.getOrNull() == now.toLocalDate() }
    val gymLast7d = gymStatus.timesThisWindow
    val skips = db.historyEventDao().getForDomain("gym_skip").map { it.toIsoLocalDateTime() }
    val skipped = isSkipped(routine.times, routine.perDays, skips, timestamps, now)
    val color = gymRingColorName(gymLast7d, target, todayDone, skipped)
    return GymRing(
        fill = if (target > 0) (gymLast7d.toFloat() / target).coerceIn(0f, 1f) else 0f,
        color = color,
        gymLast7d = gymLast7d,
        gymTarget = target,
        todayDone = todayDone,
    )
}

/** Puts today's partner and friends counts on every placed widget as soon as one is logged. */
internal suspend fun refreshSocialStateForAllWidgets(context: Context, db: LifeOpsDatabase, now: LocalDateTime) {
    val partner = daysSince(db.historyEventDao().getLastTimestampForDomain("partner"), now)
    val friends = daysSince(db.historyEventDao().getLastTimestampForDomain("friends"), now)
    for (glanceId in GlanceAppWidgetManager(context).getGlanceIds(BriefingWidget::class.java)) {
        val current = try {
            getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)[WidgetKeys.BRIEFING_JSON]
                ?.let { BriefingState.fromJson(it) }
        } catch (e: JSONException) {
            null
        } ?: BriefingState.empty()
        val updated = current.copy(partnerDaysSince = partner, friendDaysSince = friends)
        updateAppWidgetState(context, glanceId) { prefs -> prefs[WidgetKeys.BRIEFING_JSON] = updated.toJson() }
        BriefingWidget().update(context, glanceId)
    }
}

/**
 * Recomputes just the gym-adherence ring ([computeGymRing]) against
 * whatever [HistoryEventDao] rows exist RIGHT NOW, and pushes it into every
 * placed widget instance's [NextTasksState.gymRing]/[BriefingState.gymLast7d]/
 * [BriefingState.gymTarget] -- the "one code path for 'given current
 * history, what does gym status look like now'" this file's log/skip-gym
 * quick actions need, shared with [LifeOpsComputeWorker]'s own periodic tick
 * (which reaches the same [computeGymRing] call via [runComputeTick] /
 * [applyComputeTickResult]). Called from `ui/PanelActionsClient.logGym`/
 * `skipGym` so a tap is reflected immediately instead of waiting up to 15
 * minutes for the next periodic tick.
 *
 * Deliberately narrower than [applyComputeTickResult]: it does NOT
 * recompute [Attention.compute]'s full reasons/state (that needs the same
 * real overdue/courseworkAtRisk/dueToday/discretionary facts
 * [runComputeTick] assembles from a live FlowSavvy fetch, which a gym
 * log/skip tap has no reason to trigger -- and BriefingState doesn't persist
 * those raw facts, only their rendered [AttentionReason]s, so there is
 * nothing to losslessly recompute them from without a real fetch) -- only
 * the gym-specific fields are touched here. Any gym-cadence attention
 * reason reconciles on the next periodic tick or a manual "Run
 * catchup"/force-refresh, same as every other attention input already does
 * between ticks (e.g. weather/temperature).
 */
internal suspend fun refreshGymStateForAllWidgets(context: Context, db: LifeOpsDatabase, now: LocalDateTime) {
    val gymRing = RoutineRules.current(context, db, now).apply(computeGymRing(db, now))
    val manager = GlanceAppWidgetManager(context)
    for (glanceId in manager.getGlanceIds(BriefingWidget::class.java)) {
        val currentNextTasks = try {
            getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)[WidgetKeys.NEXT_TASKS_JSON]
                ?.let { NextTasksState.fromJson(it) }
        } catch (e: JSONException) {
            null
        } ?: NextTasksState(tasks = emptyList())
        persistNextTasksForInstance(context, glanceId, currentNextTasks.copy(gymRing = gymRing))

        val currentBriefing = try {
            getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)[WidgetKeys.BRIEFING_JSON]
                ?.let { BriefingState.fromJson(it) }
        } catch (e: JSONException) {
            null
        } ?: BriefingState.empty()
        val updated = currentBriefing.copy(gymLast7d = gymRing.gymLast7d, gymTarget = gymRing.gymTarget)
        updateAppWidgetState(context, glanceId) { prefs -> prefs[WidgetKeys.BRIEFING_JSON] = updated.toJson() }
        BriefingWidget().update(context, glanceId)
    }
}

/**
 * Runs [plan] (`GymSchedule.kt`'s real scheduling engine) against real
 * persisted state -- the "gym" [RoutineEntity]'s target (falling back to
 * [GymRules]'s own default), completed-gym dates within the current 7-day
 * window ([HistoryEventDao]), and a real 14-day candidate window built via
 * [gymDaysRespectingBlocks] -- so a blocked day
 * (`ui/PanelActionsClient.blockDay`) actually changes what [plan] would
 * schedule/alert on, not just a Room row nothing reads. Called from
 * `blockDay`'s on-device action.
 */
internal suspend fun computeGymPlanRespectingBlocks(
    db: LifeOpsDatabase, now: LocalDateTime, busyEvenings: Set<LocalDate> = emptySet(),
): GymPlan {
    val persistedGym = db.routineDao().getById("gym")
    val rules = gymRulesFrom(persistedGym)
    val today = now.toLocalDate()
    val completedDates = gymCompletedInTrailingWindow(db, today)
    val days = gymDaysRespectingBlocks(db.blockedDayDao(), today, days = 14, busyEvenings = busyEvenings)
    val input = GymInput(
        today = today,
        completedCount = completedDates.size,
        completedDates = completedDates.toList(),
        days = days,
        rules = rules,
    )
    return plan(input)
}

/** The trailing-7-day set of dates the "gym" [HistoryEventDao] domain
 * recorded a real session on -- the same rolling window
 * `gather.py`'s `gym_input` uses for `completed_count`/`completed_dates`
 * (see that function's own "ROLLING 7-day windows, not the calendar week"
 * comment). Shared by [computeGymPlanRespectingBlocks] and
 * [runGymPlanCycle] (`GymPlanCycle.kt`) so both read this real signal the
 * exact same way instead of two independently-drifting copies. */
internal suspend fun gymCompletedInTrailingWindow(db: LifeOpsDatabase, today: java.time.LocalDate): Set<java.time.LocalDate> {
    val windowStart = today.minusDays(6)
    return db.historyEventDao().getTimestampsIsoForDomain("gym")
        .mapNotNull { runCatching { LocalDateTime.parse(it).toLocalDate() }.getOrNull() }
        .filter { !it.isBefore(windowStart) }
        .toSet()
}

/** Shows [alertText] on every widget for the rest of today (the "block day" action);
 * the next tick recomputes it with its fuller context. */
internal suspend fun applyGymPlanAlertToNudges(context: Context, alertText: String) {
    val today = java.time.LocalDate.now()
    StickyNudges.publish(context, StickyNudges.GYM, alertText, today)
    // A refused post is not recorded, so the next tick tries again.
    Reminders.postOnce(context, StickyNudges.GYM, "$today|$alertText", "Gym", alertText)
}

private fun daysSince(lastEpochMillis: Long?, now: LocalDateTime): Int? =
    lastEpochMillis?.let { Duration.between(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDateTime(), now).toDays().toInt() }

/** The saved routine for [id], or [default] when none is saved or it is unreadable. */
private suspend fun persistedRoutine(db: LifeOpsDatabase, id: String, default: Routine): Routine =
    db.routineDao().getById(id)?.let { runCatching { it.toRoutine() }.getOrNull() } ?: default

private suspend fun isRoutineSkipped(db: LifeOpsDatabase, routine: Routine, done: List<String>, now: LocalDateTime): Boolean =
    isSkipped(routine.times, routine.perDays, db.historyEventDao().getTimestampsIsoForDomain("${routine.id}_skip"), done, now)

/** Social nudges: real days-since-last for "partner"/"friends" from
 * [HistoryEventDao], fed through `SocialSchedule.kt`'s `plan`. Uses
 * persisted [RoutineDao] rows for cadence when present, falling back to
 * `routine_store.py`'s own defaults (`times=1, per_days=7,
 * anchor=since_last` for both) otherwise. A skipped or [silenced] one stays quiet. */
internal suspend fun computeSocialNudges(
    db: LifeOpsDatabase,
    now: LocalDateTime,
    silenced: Set<String> = emptySet(),
): List<String> {
    val partnerRoutine = persistedRoutine(db, "partner", partnerRoutine())
    val friendsRoutine = persistedRoutine(db, "friends", friendsRoutine())
    suspend fun days(routine: Routine): Int? {
        if (routine.id in silenced) return null
        val done = db.historyEventDao().getTimestampsIsoForDomain(routine.id)
        if (isRoutineSkipped(db, routine, done, now)) return null
        return daysSince(db.historyEventDao().getLastTimestampForDomain(routine.id), now)
    }
    return plan(days(partnerRoutine), days(friendsRoutine), partnerRoutine, friendsRoutine).nudges
}

/** Meal-due nudge: the "meal" history against the saved meal routine
 * (`MealSchedule.kt`'s default otherwise). A skip silences it. */
internal suspend fun computeMealNudge(db: LifeOpsDatabase, now: LocalDateTime): String? {
    val routine = persistedRoutine(db, "meal", mealRoutine())
    val done = db.historyEventDao().getTimestampsIsoForDomain("meal")
    if (isRoutineSkipped(db, routine, done, now)) return null
    return if (status(routine, done, now).due) "Meal prep is due -- plan groceries and cook." else null
}

/** Full output of one [runComputeTick] run -- everything
 * [applyComputeTickResult] needs to persist into the widget-visible
 * [NextTasksState]/[BriefingState] shapes. */
internal data class ComputeTickResult(
    val nextTasks: NextTasksState,
    val attention: AttentionResult,
    val gymLast7d: Int,
    val gymTarget: Int,
    val discretionaryDollars: Int?,
    val courseworkHoursNext7d: Double,
    val nudges: List<String>,
    val partnerDaysSince: Int? = null,
    val friendDaysSince: Int? = null,
    val hasLocalTasks: Boolean = false,
)

/**
 * The actual on-device compute tick: fetch real FlowSavvy data, persist it
 * durably to Room, run every engine this file's top-level kdoc lists as
 * wired against that real data, and fold the results into one deterministic
 * [Attention.compute] call. This is the fully testable core -- no
 * Context/WorkManager/Glance dependency -- that [LifeOpsComputeWorker.doWork]
 * wires up with real dependencies and tests exercise directly against an
 * in-memory Room database and a fixture [FlowSavvyFetch].
 */
internal suspend fun runComputeTick(
    db: LifeOpsDatabase,
    fetch: FlowSavvyFetch,
    discretionaryDollars: Int?,
    now: LocalDateTime = LocalDateTime.now(),
    // Defaults to null (== the old, always-null behavior) so every existing
    // caller/test that doesn't care about system health is unaffected.
    // [LifeOpsComputeWorker.doComputeTick] is the one real caller that passes
    // a real value, computed via OnDeviceSystemHealth.kt's
    // computeOnDeviceSystemHealth BEFORE this tick's own FlowSavvy fetch runs
    // -- see that file's top-level kdoc point 6 for why.
    systemHealth: SystemHealth? = null,
    // The rule script's answer for this tick (rules/RoutineRules.kt); null is the built-in rules.
    rules: RuledRoutines? = null,
    hours: WorkHours = WorkHours(Duration.ofHours(3)),
    // Phone calendar time that is already taken.
    busy: List<TimeSpan> = emptyList(),
): ComputeTickResult {
    val fetched = fetch.fetch(now)

    // Durable local task cache -- survives a transient FlowSavvy fetch
    // failure on a later tick (see TaskCacheEntity's kdoc: "the last known
    // state of THIS specific remote task").
    val taskEntities = fetched.incompleteTasks.mapNotNull { t ->
        val id = t.id ?: return@mapNotNull null
        val dueMillis = t.dueDateTime?.let {
            runCatching { LocalDateTime.parse(it).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrNull()
        }
        TaskCacheEntity(id = id, title = t.title ?: "", dueAtEpochMillis = dueMillis, completed = t.completed)
    }
    db.taskCacheDao().upsertAll(taskEntities)

    // Tasks kept on the phone count like any other, and replace their FlowSavvy originals.
    val owned = db.ownedTaskDao().getAll()
    val assignments = assignmentsFromTasks(withOwnedTasks(fetched.incompleteTasks, owned), now)
    // Deadline warnings name work that is not available yet too: hearing later is too late.
    val overdue = overdueItemsFrom(assignments)
    val dueToday = dueTodayTitles(assignments)
    // A title that is short of time is listed once, with how late it would be.
    val short = shortOfTime(assignments, now, hours, busy = busy, undated = undatedDue(owned))
    val courseworkAtRisk = (courseworkAtRiskTitles(assignments) - short.map { it.title }.toSet() +
        short.map { it.reason }).distinct()
    val hoursNext7d = courseworkHoursNext7d(assignments)

    val gymRing = computeGymRing(db, now).let { rules?.apply(it) ?: it }
    val silenced = rules?.silenced.orEmpty()
    val nudges = computedNudges(db, now, rules)

    val facts = AttentionFacts(
        overdue = overdue,
        courseworkAtRisk = courseworkAtRisk,
        dueToday = dueToday,
        discretionaryDollars = discretionaryDollars?.toDouble(),
        gymLast7d = gymRing.gymLast7d.takeUnless { gymRing.color == GYM_SKIPPED || "gym" in silenced },
        gymTarget = gymRing.gymTarget,
    )
    // See this file's top-level kdoc + OnDeviceSystemHealth.kt for the
    // real on-device SystemHealth design [systemHealth] now carries.
    val attention = compute(facts, system = systemHealth)

    val nextTasksState = NextTasksState(
        tasks = nextTasksFromSchedule(fetched.scheduleItems, now),
        events = todayEventsFromSchedule(fetched.scheduleItems, now),
        gymRing = gymRing,
        weather = null, // weather is written by PhoneWeather.kt directly onto widget state; not this tick's concern
        fetchedAtEpochMillis = now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
    )

    return ComputeTickResult(
        nextTasks = nextTasksState,
        attention = attention,
        gymLast7d = gymRing.gymLast7d,
        gymTarget = gymRing.gymTarget,
        discretionaryDollars = discretionaryDollars,
        courseworkHoursNext7d = hoursNext7d,
        nudges = nudges,
        partnerDaysSince = daysSince(db.historyEventDao().getLastTimestampForDomain("partner"), now),
        friendDaysSince = daysSince(db.historyEventDao().getLastTimestampForDomain("friends"), now),
        hasLocalTasks = owned.any { it.remainingDurationMillis > 0 },
    )
}

// ---------------------------------------------------------------------
// Widget-state persistence -- same shapes/keys the old server-fed path used,
// so BriefingWidget's read side needs no change (see this file's top-level
// kdoc's "what this tick actually wires" section).
// ---------------------------------------------------------------------

/** Shared by [LifeOpsComputeWorker]'s periodic tick, [NextTasksPersistWorker]'s
 * FCM path, and [CompleteTaskAction], so a fresh [NextTasksState] is
 * persisted identically (including [PendingRemovals] reconciliation) from
 * any path. Moved here from the now-deleted `NextTasksRefreshWorker.kt`
 * (see this file's bottom section) -- logic unchanged. */
internal suspend fun persistNextTasksForInstance(context: Context, glanceId: GlanceId, state: NextTasksState) {
    updateAppWidgetState(context, glanceId) { prefs ->
        val now = System.currentTimeMillis()
        val pending = PendingRemovals.readActive(prefs, now)
        if (pending.isEmpty()) {
            prefs[WidgetKeys.NEXT_TASKS_JSON] = state.toJson()
            return@updateAppWidgetState
        }

        val incomingIds = state.tasks.map { it.id }.toSet()
        val confirmedComplete = pending.keys.filterNot { it in incomingIds }.toSet()
        val stillPresent = pending.keys - confirmedComplete
        val confirmedFailed = stillPresent.filter { id -> pending.getValue(id).isPastGrace(now) }.toSet()

        val resolved = confirmedComplete + confirmedFailed
        if (resolved.isNotEmpty()) PendingRemovals.clearConfirmed(prefs, resolved)

        val toMask = stillPresent - confirmedFailed
        val filtered = if (toMask.isEmpty()) state else state.copy(tasks = state.tasks.filterNot { it.id in toMask })
        prefs[WidgetKeys.NEXT_TASKS_JSON] = filtered.toJson()
    }
    BriefingWidget().update(context, glanceId)
}

/** Applies one [ComputeTickResult] to every placed widget instance: the
 * next-tasks/gym-ring snapshot wholesale (via [persistNextTasksForInstance]),
 * and the attention/gym/money/coursework fields merged into whatever
 * [BriefingState] is already persisted (preserving fields this tick doesn't
 * compute, e.g. weather/sleep/notable events, the same "merge, don't
 * clobber" shape [refreshYnabCategoriesIfConfigured] already uses). */
internal suspend fun applyComputeTickResult(context: Context, result: ComputeTickResult) {
    val manager = GlanceAppWidgetManager(context)
    for (glanceId in manager.getGlanceIds(BriefingWidget::class.java)) {
        persistNextTasksForInstance(context, glanceId, result.nextTasks)

        val current = try {
            getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)[WidgetKeys.BRIEFING_JSON]
                ?.let { BriefingState.fromJson(it) }
        } catch (e: JSONException) {
            null
        } ?: BriefingState.empty()

        // NOTE: `text` is deliberately left untouched (== current.text) here.
        // A prior task's brief asked for an on-device LLM call to populate
        // it, but `text`'s real Python-side source (`daily_briefing()` in
        // `lifeops/llm.py`) was already retired 2026-07-15 -- see
        // AnthropicClient.kt's top-level kdoc for the full reasoning
        // ("not worth the cost, latency, or hallucination surface for
        // restating a plain string"). Reintroducing that call here would
        // silently reverse a documented architecture decision using an
        // invented prompt, not a faithful port -- flagged as this change's
        // primary judgment call rather than done silently.
        val updated = current.copy(
            gymLast7d = result.gymLast7d,
            gymTarget = result.gymTarget,
            discretionaryDollars = result.discretionaryDollars ?: current.discretionaryDollars,
            // Without a task account "0.0h" would read as a real, empty week.
            courseworkHoursNext7d = result.courseworkHoursNext7d
                .takeIf { result.hasLocalTasks || WidgetConfigStore.getFlowSavvyToken(context) != null },
            attentionState = result.attention.state.name.lowercase(),
            attentionSymbol = result.attention.symbol,
            attentionLabel = result.attention.label,
            attentionHeadline = result.attention.headline,
            reasons = result.attention.reasons.map {
                UiAttentionReason(
                    domain = it.domain.name.lowercase(),
                    severity = it.severity.name.lowercase(),
                    title = it.title,
                    recommendedAction = it.recommendedAction,
                    due = it.due,
                )
            },
            nudges = result.nudges + StickyNudges.active(context, java.time.LocalDate.now()),
            partnerDaysSince = result.partnerDaysSince ?: current.partnerDaysSince,
            friendDaysSince = result.friendDaysSince ?: current.friendDaysSince,
            fetchedAtEpochMillis = System.currentTimeMillis(),
        )
        updateAppWidgetState(context, glanceId) { prefs ->
            prefs[WidgetKeys.BRIEFING_JSON] = updated.toJson()
            prefs[WidgetKeys.LAST_FETCHED_AT] = System.currentTimeMillis()
        }
        BriefingWidget().update(context, glanceId)
    }
}

// ---------------------------------------------------------------------
// The WorkManager periodic worker itself.
// ---------------------------------------------------------------------

/** Routine notifications and on-phone tasks; after a tick, and when a wake alarm goes off. */
internal suspend fun runRoutinesOnDue(context: Context) {
    val url = WidgetConfigStore.getFlowSavvyBaseUrl(context)
    val token = WidgetConfigStore.getFlowSavvyToken(context)
    val db = LifeOpsDatabase.getInstance(context)
    val now = LocalDateTime.now()
    val rules = RoutineRules.current(context, db, now)
    runRoutineOnDue(
        context, db, now,
        gymPlanned = url != null && token != null,
        flowSavvy = routineTaskCreator(context, url, token),
        silenced = rules.silenced,
        gates = rules.states.mapValues { it.value.gate },
    )
}

/**
 * The sole periodic on-device tick going forward -- replaces
 * `NextTasksRefreshWorker` (deleted; see this file's top-level kdoc) as the
 * one WorkManager job [BaseBriefingWidgetReceiver] schedules on widget
 * placement and cancels once the last instance is removed. Keeps every
 * orthogonal responsibility the old worker piggybacked on its 15-min cadence
 * (reverting expired optimistic task completions, phone-side location/
 * weather reporting, the YNAB category-balance refresh) unchanged, and
 * replaces its home-server JSON fetch with the real engine-driven
 * [runComputeTick].
 */
class LifeOpsComputeWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        // Covers widgets placed before the watch existed and a permission taken back since.
        CalendarWatch.sync(applicationContext)
        // A periodic tick (UNIQUE_PERIODIC_WORK_NAME) and any manually
        // enqueued one (UNIQUE_ONE_TIME_WORK_NAME, via enqueueOnce) are two
        // INDEPENDENT unique-work chains -- WorkManager's uniqueness
        // guarantee is scoped per name, so nothing stops the periodic tick
        // and a manual trigger from running doWork() concurrently on two
        // threads. A review caught that this is a real exposure for
        // runChoreCycle specifically: two concurrent runs can both read the
        // same not-yet-`processed` completed task before either persists,
        // and both create a duplicate next-occurrence in FlowSavvy. Rather
        // than trying to unify the two WorkManager unique-work chains
        // (mixing enqueueUniquePeriodicWork/enqueueUniqueWork under one name
        // has its own undefined-policy-interaction risk), this in-process
        // Mutex just serializes every doWork() call regardless of which
        // chain triggered it -- correct and sufficient because WorkManager
        // runs its workers within this app's own single process, so a
        // static Mutex genuinely covers every possible concurrent caller.
        tickMutex.withLock {
            // First, so nothing below acts on a routine that has ended.
            RoutineRemoval.catchUp(applicationContext)
            doComputeTick().also { runRoutinesOnDue(applicationContext) }.also { TaskSync.syncIfConfigured(applicationContext) }
                .also { DeadlineReminders.checkFromConfig(applicationContext) }
                .also { Pomodoro.reschedule(applicationContext) }
                .also { TimerNotice.sync(applicationContext) }
                .also { SnapshotExport.exportIfConfigured(applicationContext) }
                .also { notifyWhatNeedsAttention(applicationContext) }
                // Last, so the alarm is set from what this tick left behind.
                .also { WakeAlarms.reschedule(applicationContext) }
        }
    }

    private fun upcomingBusy(): List<TimeSpan> =
        Instant.now().let { PhoneCalendar.busy(applicationContext, it, it.plus(Duration.ofDays(120))) }

    private suspend fun doComputeTick(): Result {
        // Unconditional, same as the old worker: a stuck optimistic
        // completion (PendingRemovals.kt) must revert even with zero
        // connectivity.
        revertExpiredPendingCompletions(applicationContext)

        // Best-effort, self-gated, and deliberately run before any
        // config/reachability check below -- same reasoning as the old
        // worker (weather/location have zero dependency on the panel or
        // FlowSavvy being configured at all).
        reportLocationIfDue(applicationContext)
        reportWeatherIfDue(applicationContext)
        refreshYnabCategoriesIfConfigured(
            applicationContext,
            force = inputData.getBoolean(INPUT_FORCE_YNAB_REFRESH, false),
        )

        val now = LocalDateTime.now()
        val db = LifeOpsDatabase.getInstance(applicationContext)

        // Weekly digest (llm.py's weekly_digest, the on-device port of
        // runner.py's Sunday-only run_digest) -- self-gated same as
        // reportLocationIfDue/reportWeatherIfDue/refreshYnabCategoriesIfConfigured
        // above, deliberately run before the FlowSavvy config check below:
        // the digest has zero dependency on FlowSavvy, only on local history
        // + an Anthropic API key, same reasoning weather/location already
        // established for their own zero-FlowSavvy-dependency pieces.
        runWeeklyDigestIfDue(applicationContext, db, now)

        // YNAB categorize/approve/hold/cover write tick (YnabWrite.kt's port
        // of runner.py's run_ynab) -- self-gated once/day same as the digest
        // above, deliberately run before the FlowSavvy config check below:
        // it has zero dependency on FlowSavvy, only on a configured YNAB
        // token (and optionally an Anthropic API key for novel payees).
        // Ungated (no BiometricGate call) -- see YnabWrite.kt's top-level
        // kdoc for why this matches run_ynab's own unattended, background
        // behavior in the Python source.
        runYnabWriteTickIfConfigured(applicationContext, now)

        // Read here, BEFORE the FlowSavvy-configured branch below, so both
        // branches (configured and not) can use the same value -- neither
        // depends on FlowSavvy itself (see readCurrentDiscretionaryDollars'
        // own kdoc: it reads back what refreshYnabCategoriesIfConfigured,
        // called unconditionally above, already computed from local YNAB
        // state).
        val discretionaryDollars = readCurrentDiscretionaryDollars(applicationContext)

        // Read BEFORE this tick's own FlowSavvy fetch below -- see
        // OnDeviceSystemHealth.kt's top-level kdoc point 6 for why computing
        // this after would be circular (a fetch that just succeeded would
        // always look perfectly fresh, making staleness undetectable). Also
        // moved above the FlowSavvy-configured branch (unlike the fetch
        // itself) since system health has zero dependency on FlowSavvy and
        // both branches below need it.
        val systemHealth = computeOnDeviceSystemHealth(applicationContext, now)

        WidgetConfigStore.importFlowSavvyConfigFileIfPresent(applicationContext)
        val flowSavvyBaseUrl = WidgetConfigStore.getFlowSavvyBaseUrl(applicationContext)
        val flowSavvyToken = WidgetConfigStore.getFlowSavvyToken(applicationContext)
        if (flowSavvyBaseUrl == null || flowSavvyToken == null) {
            // FlowSavvy isn't configured yet, so there is no coursework/task
            // data to compute overdue/due-today/coursework-at-risk facts
            // from, and the chore/gym-plan write-back cycles below (which
            // both need a live FlowSavvyClient) can't run either. But that
            // is NOT a reason to skip the entire tick the way this branch
            // used to (`return Result.success()` right here, before ever
            // calling runComputeTick/applyComputeTickResult): gym adherence,
            // social/meal nudges, the discretionary-dollars figure just read
            // above, and system health are all local-only facts with zero
            // FlowSavvy dependency, and Attention.compute can produce a
            // real, correctly-titled attention_state/reasons/headline from
            // just those -- see EmptyFlowSavvyFetch's own kdoc for the full
            // "why," including the live-device null-title-reason-card bug
            // this fixes (stale/foreign BRIEFING_JSON data left un-
            // regenerated forever because this branch used to bail before
            // ever writing fresh state).
            Log.i(TAG, "FlowSavvy is not configured: running a partial compute tick (no coursework/gym-plan/chore facts)")
            val rules = RoutineRules.tick(applicationContext, db, now)
            val result = runComputeTick(db, EmptyFlowSavvyFetch, discretionaryDollars, now, systemHealth = systemHealth, rules = rules,
                hours = planningHours(applicationContext), busy = upcomingBusy())
            applyComputeTickResult(applicationContext, result)
            val evenings = PhoneCalendar.gymEvenings(applicationContext, now.toLocalDate())
            publishGymPlanAlert(applicationContext, computeGymPlanRespectingBlocks(db, now, busyEvenings = evenings).alert, now.toLocalDate())
            return Result.success()
        }

        val client = FlowSavvyClient(flowSavvyBaseUrl, flowSavvyToken)

        // Chore next-occurrence write-back (runChoreCycle/ChoreCycle.kt) --
        // wrapped in its OWN try/catch, deliberately separate from the main
        // tick's below: a hiccup on this write-capable path shouldn't block
        // the read-only attention/next-tasks compute this tick is centered
        // on, and vice versa. Errors are logged, not rethrown -- same "one
        // domain's failure doesn't abort the others" posture the old Python
        // `_run()` sweep had per-domain.
        //
        // Catches `Exception` broadly, not just the two named FlowSavvy
        // types -- a review caught that the original narrower catch let a
        // malformed JSON response (JSONException from FlowSavvyClient's own
        // parsing) or any other unexpected failure inside runChoreCycle
        // propagate straight out of doWork(), aborting the ENTIRE tick
        // (including gym/social/attention below) rather than being isolated
        // to just the chore write-back, exactly the failure mode this
        // try/catch's own comment above says it exists to prevent.
        try {
            runChoreCycle(db, RealChoreCompletedFetch(client), RealChoreTaskCreator(client), now)
        } catch (e: Exception) {
            Log.e(TAG, "chore cycle failed, isolated from the rest of this tick", e)
        }

        // systemHealth was already computed above (before the FlowSavvy-
        // configured check) -- still BEFORE this tick's own FlowSavvy fetch
        // below, which is what actually matters here: see
        // OnDeviceSystemHealth.kt's top-level kdoc point 6 for why computing
        // it after the fetch would be circular (a fetch that just succeeded
        // would always look perfectly fresh, making staleness undetectable).

        // Fetched ONCE here (rather than inside runComputeTick, which used to
        // own this fetch) so gym-plan-cycle's day-context assembly
        // (buildGymCandidateDays' deadlineHeavy input) can reuse the exact
        // same already-fetched incomplete-tasks list runComputeTick's own
        // coursework-at-risk/overdue/due-today math is built from, instead of
        // issuing a second, redundant `list_items(itemType="task", ...)` call
        // every tick -- see GymPlanCycle.kt's top-level kdoc.
        val fetchResult = try {
            RealFlowSavvyFetch(client).fetch(now)
        } catch (e: FlowSavvyConnectionException) {
            Log.e(TAG, "FlowSavvy unreachable during on-device compute tick", e)
            RoutineRules.tick(applicationContext, db, now)
            // Not retry(): in backoff, hours long, this run would hold up every
            // tick asked for after it, local alarms included. The next one tries.
            return Result.success()
        } catch (e: FlowSavvyHttpException) {
            // Mirrors the old worker's "malformed body shouldn't crash the
            // worker or hammer a response shape that won't change" posture.
            Log.e(TAG, "FlowSavvy returned an error during on-device compute tick", e)
            RoutineRules.tick(applicationContext, db, now)
            return Result.success()
        }
        // Only reached when the fetch above actually succeeded (both catch
        // blocks above return early) -- mark FlowSavvy's on-device sync
        // marker fresh for the NEXT tick's staleness computation. See
        // OnDeviceSystemHealth.kt's recordFlowSavvySyncSuccess kdoc.
        recordFlowSavvySyncSuccess(applicationContext, now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())

        // Real gym scheduling write-back (runGymPlanCycle/GymPlanCycle.kt) --
        // wrapped in its OWN try/catch for the exact same reason the chore
        // cycle above is: a hiccup on this write-capable path (a malformed
        // event/task response, an unexpected FlowSavvy error creating a gym
        // block) must not abort the read-only attention/next-tasks compute
        // below, and vice versa. If FlowSavvy is otherwise reachable (this
        // point is only reached once the primary fetch above already
        // succeeded), gym-plan-cycle's own reads (scheduled gym tasks,
        // calendar events, existing wind-down blocks) are attempted fresh
        // every tick regardless of whether a PRIOR tick's gym cycle failed --
        // there is no persisted "gym cycle succeeded" state to get stuck on.
        try {
            val gymPlan = runGymPlanCycle(
                db,
                RealGymPlanFetch(client),
                withOwnedTasks(fetchResult.incompleteTasks, db.ownedTaskDao().getAll()),
                RealGymTaskCreator(client),
                RealGymTaskDeleter(client),
                now,
                busyEvenings = PhoneCalendar.gymEvenings(applicationContext, now.toLocalDate()),
                booked = PrefsGymBookedStore(applicationContext),
                silenced = "gym" in RoutineRules.current(applicationContext, db, now).silenced,
            )
            publishGymPlanAlert(applicationContext, gymPlan.alert, now.toLocalDate())
        } catch (e: Exception) {
            Log.e(TAG, "gym plan cycle failed, isolated from the rest of this tick", e)
        }

        RuleStore(applicationContext).saveFetched(fetchResult, now)
        val rules = RoutineRules.tick(applicationContext, db, now)
        val result = runComputeTick(db, FlowSavvyFetch { fetchResult }, discretionaryDollars, now, systemHealth = systemHealth, rules = rules,
            hours = planningHours(applicationContext), busy = upcomingBusy())

        applyComputeTickResult(applicationContext, result)
        return Result.success()
    }

    /** Reads back whatever `discretionaryCurrentDollars`
     * [refreshYnabCategoriesIfConfigured] just computed (from any placed
     * widget instance's persisted [BriefingState] -- they're all written the
     * same value in the same call) so this tick's [AttentionFacts] uses the
     * real, current YNAB figure rather than re-deriving it. `null` if no
     * widget instance exists yet or none has a YNAB figure -- the money
     * branch of [Attention.compute] already treats `null` as "not
     * applicable," not "zero." */
    private suspend fun readCurrentDiscretionaryDollars(context: Context): Int? {
        val manager = GlanceAppWidgetManager(context)
        for (glanceId in manager.getGlanceIds(BriefingWidget::class.java)) {
            val value = try {
                getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)[WidgetKeys.BRIEFING_JSON]
                    ?.let { BriefingState.fromJson(it) }
                    ?.discretionaryCurrentDollars
            } catch (e: JSONException) {
                null
            }
            if (value != null) return value
        }
        return null
    }

    /** Restores any task whose pending completion (checkbox tap) has passed
     * the ~10-min hard timeout without ever being confirmed complete or
     * confirmed failed -- see [PendingRemovals.takeExpired]. Moved here from
     * the now-deleted `NextTasksRefreshWorker.kt`, unchanged. */
    private suspend fun revertExpiredPendingCompletions(context: Context) {
        val manager = GlanceAppWidgetManager(context)
        val now = System.currentTimeMillis()
        for (glanceId in manager.getGlanceIds(BriefingWidget::class.java)) {
            var didRestore = false
            updateAppWidgetState(context, glanceId) { prefs ->
                val expired = PendingRemovals.takeExpired(prefs, now)
                if (expired.isEmpty()) return@updateAppWidgetState
                val currentJson = prefs[WidgetKeys.NEXT_TASKS_JSON] ?: return@updateAppWidgetState
                val current = try {
                    NextTasksState.fromJson(currentJson)
                } catch (e: JSONException) {
                    return@updateAppWidgetState
                }
                val existingIds = current.tasks.map { it.id }.toSet()
                val restored = expired.filterNot { it.id in existingIds }
                if (restored.isEmpty()) return@updateAppWidgetState
                prefs[WidgetKeys.NEXT_TASKS_JSON] = current.copy(tasks = current.tasks + restored).toJson()
                didRestore = true
            }
            if (didRestore) BriefingWidget().update(context, glanceId)
        }
    }

    companion object {
        private const val TAG = "LifeOpsComputeWorker"
        const val INPUT_FORCE_YNAB_REFRESH = "force_ynab_refresh"
        const val UNIQUE_PERIODIC_WORK_NAME = "lifeops_compute_tick_periodic"

        /** Shared unique name for every manually-triggered one-time tick
         * (widget placement, "run catchup"/"force refresh", Settings' Save
         * button, the delayed post-YNAB-tile-tap refresh). Every call site
         * used to call `WorkManager.enqueue()` directly with no unique name
         * at all, which meant e.g. two quick taps of "Run catchup", or a
         * manual tap landing while the periodic tick happened to be running,
         * could execute [LifeOpsComputeWorker.doWork] concurrently on two
         * threads -- both read-merge-write [applyComputeTickResult]'s
         * per-instance Glance state independently, so the loser's write
         * (its `nudges`/`attentionState`) could be silently clobbered by the
         * winner's stale `current` read. Routing every manual trigger through
         * [enqueueOnce] with `ExistingWorkPolicy.KEEP` collapses redundant
         * concurrent requests into whichever one is already
         * queued/running, closing that race for the common case (repeated
         * manual taps) without changing any call site's existing
         * fire-and-forget semantics. */
        private const val UNIQUE_ONE_TIME_WORK_NAME = "lifeops_compute_tick_once"
        private const val MIN_BACKOFF_MS = 30_000L

        /** Serializes every [doWork] call -- see [doWork]'s own comment for
         * why WorkManager's unique-work-name mechanism alone (the
         * [UNIQUE_ONE_TIME_WORK_NAME] fix above) doesn't cover a periodic
         * tick racing a manual one. A single companion-object [Mutex] is
         * correct here specifically because WorkManager executes workers
         * within this app's own process, not a separate one. */
        internal val tickMutex = Mutex()

        /** Schedules the recurring 15-minute tick -- same cadence/backoff
         * policy the old `NextTasksRefreshWorker` used. Safe to call multiple
         * times: `ExistingPeriodicWorkPolicy.KEEP` means a repeat call (e.g.
         * `onEnabled` firing again) won't reset an already-scheduled
         * request's interval/backoff. */
        fun schedulePeriodic(context: Context) {
            val request = PeriodicWorkRequestBuilder<LifeOpsComputeWorker>(15, TimeUnit.MINUTES)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, MIN_BACKOFF_MS, TimeUnit.MILLISECONDS)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        /** Enqueues a single manually-triggered tick. Every caller that used
         * to build its own `OneTimeWorkRequestBuilder<LifeOpsComputeWorker>()`
         * and call the plain, non-unique `WorkManager.enqueue()` should call
         * this instead -- see [UNIQUE_ONE_TIME_WORK_NAME]'s kdoc for why.
         * [configure] lets a caller customize the request (e.g. input data,
         * expedited policy, initial delay) before it's enqueued. */
        fun enqueueOnce(
            context: Context,
            policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP,
            configure: OneTimeWorkRequest.Builder.() -> OneTimeWorkRequest.Builder = { this },
        ) {
            val request = OneTimeWorkRequestBuilder<LifeOpsComputeWorker>().configure().build()
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_ONE_TIME_WORK_NAME, policy, request)
        }
    }
}
