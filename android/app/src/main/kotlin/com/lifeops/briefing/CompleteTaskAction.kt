package com.lifeops.briefing

import android.content.Context
import android.net.Uri
import android.util.Log
import com.lifeops.briefing.availability.NotAvailableException
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.state.updateAppWidgetState
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import java.io.IOException
import java.net.HttpURLConnection

/**
 * Fired when the user taps a task's checkbox in the widget. Tries
 * `/api/tasks/{id}/complete` on the Tailscale-gated panel first -- that
 * completes the task in FlowSavvy and returns the fresh next-tasks list in
 * the same response, so the widget updates immediately with no extra round
 * trip. If that call fails (most commonly because the phone isn't on the
 * tailnet right now), falls back to posting a "complete:<id>" signal to the
 * public ntfy topic lifeops already polls for phone->server signals (see
 * ntfy.py/runner.py's ingest()); the next ingest() cycle (at most ~2 min
 * away) does the actual FlowSavvy completion server-side. Since the
 * fallback has no synchronous response with a fresh task list, the checked
 * task is optimistically dropped from the locally cached list right away so
 * the checkbox doesn't look like it did nothing.
 */
class CompleteTaskAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val taskId = parameters[TASK_ID_KEY] ?: return
        // A task kept on the phone is finished here and never sent anywhere.
        if (completeOwnedTask(context, LifeOpsDatabase.getInstance(context), taskId)) {
            localTasksChanged(context)
            return
        }
        val baseUrl = WidgetConfigStore.getBaseUrl(context)
        val token = WidgetConfigStore.getToken(context)

        if (baseUrl != null && token != null) {
            try {
                val body = completeTaskDirect(baseUrl, token, taskId)
                val state = NextTasksState.fromApiResponse(body, System.currentTimeMillis())
                persistNextTasksForInstance(context, glanceId, state)
                return
            } catch (e: IOException) {
                Log.w(TAG, "direct completion failed for $taskId, falling back to ntfy signal", e)
            } catch (e: org.json.JSONException) {
                // The server is reachable but returned a response we can't
                // parse (auth interstitial, proxy page, a future server
                // bug) -- just as untrustworthy as a network failure, so
                // this falls back the same way rather than crashing the
                // widget's action callback.
                Log.w(TAG, "direct completion returned a malformed response for $taskId, " +
                    "falling back to ntfy signal", e)
            }
        }

        try {
            postNtfySignal("complete:$taskId")
        } catch (e: IOException) {
            Log.e(TAG, "error posting complete signal for $taskId", e)
            return // network hiccup -- leave it checked-off-looking-unchanged; user can retap
        }

        removeTaskLocally(context, glanceId, taskId)
    }

    private fun completeTaskDirect(baseUrl: String, token: String, taskId: String): String {
        // taskId is a plain server-supplied String with no case/character
        // contract (currently numeric in practice, but not guaranteed), so
        // it's encoded into the path the same way the token is encoded into
        // the query string -- see authenticatedUrl's docstring.
        return httpRequest(
            url = authenticatedUrl(baseUrl, "/api/tasks/${Uri.encode(taskId)}/complete", token),
            method = "POST",
            requireExactCode = HttpURLConnection.HTTP_OK,
        )
    }

    private suspend fun removeTaskLocally(context: Context, glanceId: GlanceId, taskId: String) {
        updateAppWidgetState(context, glanceId) { prefs ->
            val currentJson = prefs[WidgetKeys.NEXT_TASKS_JSON]
            // A malformed persisted NEXT_TASKS_JSON shouldn't crash this
            // action callback -- leave state untouched and let the next
            // periodic pull (which replaces it wholesale) recover instead.
            val current = currentJson?.let {
                try {
                    NextTasksState.fromJson(it)
                } catch (e: org.json.JSONException) {
                    null
                }
            }
            // Prefer the title/start from the locally cached list (needed to
            // restore this row if the completion never lands -- see
            // PendingRemovals.kt); fall back to a title-less placeholder if
            // it's not there so the id is still tracked and maskable even
            // when the cache is empty/stale.
            val task = current?.tasks?.firstOrNull { it.id == taskId }
                ?: NextTask(id = taskId, title = taskId, start = null)

            // Mark this id pending-removed FIRST and unconditionally -- a
            // concurrent full refresh (periodic pull, or the one-time pull
            // on widget placement/Settings Save) landing before the
            // server-side completion catches up must not resurrect this
            // task, whether or not we have a local task list to also filter
            // right now. See PendingRemovals.kt.
            PendingRemovals.add(prefs, task, System.currentTimeMillis())

            if (current == null) return@updateAppWidgetState
            val updated = current.copy(tasks = current.tasks.filterNot { it.id == taskId })
            prefs[WidgetKeys.NEXT_TASKS_JSON] = updated.toJson()
        }
        BriefingWidget().update(context, glanceId)
    }

    companion object {
        private const val TAG = "CompleteTaskAction"
        val TASK_ID_KEY = ActionParameters.Key<String>("taskId")
    }
}

/** True when [taskId] is a phone task, which is then done. A second tap changes nothing. */
internal suspend fun completeOwnedTask(context: Context, db: LifeOpsDatabase, taskId: String): Boolean {
    if (db.ownedTaskDao().getById(taskId) == null) return false
    try {
        TaskCompletion.set(context, db, taskId, true)
    } catch (e: NotAvailableException) {
        // A widget drawn before the task was postponed; the redraw drops the row.
        Log.i("CompleteTaskAction", "$taskId: ${e.message}")
    }
    return true
}
