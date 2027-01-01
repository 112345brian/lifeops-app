package com.lifeops.briefing.ui

import android.content.Context
import com.lifeops.briefing.LifeOpsComputeWorker
import com.lifeops.briefing.computeGymRing
import com.lifeops.briefing.data.HistoryEventEntity
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.refreshGymStateForAllWidgets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId
import com.lifeops.briefing.routines.RoutineLog

/**
 * On-device quick actions: a real Room write plus an immediate recompute of what it
 * affects, with no network call. None are gated by [com.lifeops.briefing.BiometricGate],
 * which covers financial writes and LLM spending.
 */
object PanelActionsClient {

    /** On-device equivalent of `POST /api/gym/log`: logs a same-day gym
     * completion as a [HistoryEventEntity] under domain="gym" -- the EXACT
     * domain key [com.lifeops.briefing.computeGymRing] already reads (see
     * `LifeOpsComputeWorker.kt`'s own kdoc: gym history is fed through
     * [com.lifeops.briefing.Routine]/[com.lifeops.briefing.status] keyed off
     * that same "gym" domain) -- then immediately recomputes the gym ring
     * ([refreshGymStateForAllWidgets]) so the Today screen reflects it
     * without waiting for the next periodic tick. */
    suspend fun logGym(context: Context): JSONObject = withContext(Dispatchers.IO) {
        val db = LifeOpsDatabase.getInstance(context)
        val now = LocalDateTime.now()
        RoutineLog.record(db, "gym", skipped = false, atEpochMillis = now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
        refreshGymStateForAllWidgets(context, db, now)
        val ring = computeGymRing(db, now)
        JSONObject().apply {
            put("ok", true)
            put("gymLast7d", ring.gymLast7d)
            put("gymTarget", ring.gymTarget)
        }
    }

    /** On-device equivalent of `POST /api/domains/{name}/run`. Unlike the
     * Python source's real per-domain dispatch, [LifeOpsComputeWorker] has
     * no per-domain scoping -- it always recomputes every wired engine in
     * one tick (see that file's own kdoc) -- so every [name] here enqueues
     * the SAME one-time full compute tick [TodayRepository.forceRefresh]
     * already enqueues, fire-and-forget (not synchronously awaitable --
     * WorkManager has no cheap synchronous-completion API this codebase
     * already uses elsewhere). [name] is accepted for call-site/API-shape
     * compatibility and echoed back in the response, but does not change
     * what runs. */
    suspend fun runDomain(context: Context, name: String): JSONObject = withContext(Dispatchers.IO) {
        // enqueueOnce (KEEP) rather than a bare enqueue() -- collapses
        // repeated/overlapping manual triggers (this, TodayRepository.forceRefresh,
        // widget placement) into whichever tick is already queued/running,
        // instead of racing two LifeOpsComputeWorker.doWork() calls against
        // the same per-instance Glance state (see LifeOpsComputeWorker's
        // enqueueOnce kdoc for the exact clobbering scenario this avoids).
        LifeOpsComputeWorker.enqueueOnce(context)
        JSONObject().apply {
            put("ok", true)
            put("domain", name)
            put("queued", true)
        }
    }

    /** "Run catchup" is this call with `name = "catchup"`; see [runDomain]. */
    suspend fun runCatchup(context: Context): JSONObject = runDomain(context, "catchup")
}
