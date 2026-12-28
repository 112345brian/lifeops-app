package com.lifeops.briefing.ui

import com.lifeops.briefing.withoutRoutines
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.offIds
import android.content.Context
import com.lifeops.briefing.data.ownedFits
import com.lifeops.briefing.data.isAvailable
import com.lifeops.briefing.data.ownedWaiting
import com.lifeops.briefing.data.ownedTaskOrder
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import android.net.Uri
import com.lifeops.briefing.BriefingStore
import com.lifeops.briefing.LifeOpsComputeWorker
import com.lifeops.briefing.WidgetConfigStore
import com.lifeops.briefing.authenticatedUrl
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.FLOWSAVVY_SOURCE
import com.lifeops.briefing.data.supersededRemoteIds
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.httpRequest
import com.lifeops.briefing.postNtfySignal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import java.io.IOException
import java.net.HttpURLConnection
import java.time.Instant
import java.time.ZoneId

/**
 * Read/write model backing the Today and Attention screens: the same stored summary the
 * widgets draw ([com.lifeops.briefing.BriefingStore]), so both always agree.
 */
data class TodayData(
    val briefing: BriefingState,
    val nextTasks: NextTasksState,
    /** false until a summary has been worked out: [briefing] and [nextTasks] being empty
     * then says nothing about what is due. */
    val computed: Boolean,
) {
    companion object {
        val EMPTY = TodayData(BriefingState.empty(), NextTasksState(tasks = emptyList()), computed = false)
    }
}

/**
 * [next] plus the outstanding tasks kept on this phone, overdue first, then short of
 * time with [hours], then by priority. A task copied from FlowSavvy is listed once, as the phone's copy, so
 * it is edited and finished here. Work not yet available or waiting is left out.
 */
fun withLocalTasks(
    next: NextTasksState, owned: List<OwnedTaskEntity>, hours: WorkHours,
    now: Long = System.currentTimeMillis(), busy: List<TimeSpan> = emptyList(),
): NextTasksState {
    val superseded = supersededRemoteIds(owned)
    val open = owned.filter { it.remainingDurationMillis > 0 }
    val copies = open.filter { it.sourceProvider == FLOWSAVVY_SOURCE }.associateBy { it.sourceId }
    val waiting = ownedWaiting(owned)
    val remote = next.tasks.mapNotNull { task ->
        if (task.id !in superseded) task else copies[task.id]?.takeIf { it.isAvailable(now, waiting) }?.let { task.copy(id = it.id, title = it.title) }
    }
    val shown = remote.map { it.id }.toSet()
    val local = open.filter { it.id !in shown && it.isAvailable(now, waiting) }
        .sortedWith(ownedTaskOrder(ownedFits(owned, hours, Instant.ofEpochMilli(now), ZoneId.systemDefault(), busy)))
        .map { NextTask(id = it.id, title = it.title, start = null) }
    return next.copy(tasks = remote + local)
}

object TodayRepository {
    suspend fun load(context: Context): TodayData = withContext(Dispatchers.IO) {
        val stored = BriefingStore.read(context)
        val off = LifeOpsDatabase.getInstance(context).routineDao().offIds()
        TodayData(
            (stored.briefing ?: BriefingState.empty()).withoutRoutines(off),
            (stored.nextTasks ?: NextTasksState(tasks = emptyList())).withoutRoutines(off),
            stored.computed,
        )
    }

    /**
     * Same completion contract as [com.lifeops.briefing.CompleteTaskAction]
     * (direct `/api/tasks/{id}/complete` first, ntfy `complete:<id>` signal +
     * optimistic local removal as the offline fallback), reused rather than
     * reinvented.
     *
     * Intentionally NOT gated behind [com.lifeops.briefing.BiometricGate].
     * Per the locked-in product decision (`BiometricGate.kt`'s own kdoc),
     * gating applies to user-initiated writes that are financial (YNAB) or
     * spend LLM API credit -- never to routine/schedule/task actions.
     * Completing a task is the latter, same category as gym log/skip and
     * block-day (`ui/PanelActionsClient.kt`), so it stays ungated -- wiring
     * the gate here just because the primitive now exists would apply it
     * beyond its actual criterion.
     */
    suspend fun completeTask(context: Context, taskId: String) = withContext(Dispatchers.IO) {
        val baseUrl = WidgetConfigStore.getBaseUrl(context)
        val token = WidgetConfigStore.getToken(context)

        if (baseUrl != null && token != null) {
            try {
                val body = httpRequest(
                    url = authenticatedUrl(baseUrl, "/api/tasks/${Uri.encode(taskId)}/complete", token),
                    method = "POST",
                    requireExactCode = HttpURLConnection.HTTP_OK,
                )
                val state = NextTasksState.fromApiResponse(body, System.currentTimeMillis())
                BriefingStore.persistNextTasks(context, state)
                return@withContext
            } catch (e: IOException) {
                // network hiccup -- fall through to the ntfy fallback below
            } catch (e: JSONException) {
                // malformed/auth-interstitial response -- equally
                // untrustworthy, same fallback
            }
        }

        try {
            postNtfySignal("complete:$taskId")
        } catch (e: IOException) {
            // Both the direct API and the ntfy fallback failed -- propagate
            // so the caller (TodayScreen.runAction) reports a real failure
            // instead of silently returning "success" while nothing actually
            // completed. Previously this just returned here, which left the
            // task un-completed but still showed a "Complete done" snackbar
            // and a permanently-checked checkbox (see TaskRow) with no way
            // for the user to tell the tap didn't work.
            throw IOException("could not reach panel or ntfy to complete task $taskId", e)
        }
        BriefingStore.removeTask(context, taskId)
    }

    /** "Force refresh" / "refresh widget or briefing" quick action -- the
     * same one-time [LifeOpsComputeWorker] enqueue SettingsActivity's Save
     * button already performs (see that file), not a second manual-tick
     * mechanism. Routed through [LifeOpsComputeWorker.enqueueOnce] (KEEP)
     * so this can't race a concurrently-running periodic or other manual
     * tick over the same stored summary. */
    fun forceRefresh(context: Context) {
        LifeOpsComputeWorker.enqueueOnce(context)
    }
}
