package com.lifeops.briefing

import android.content.Context
import android.net.Uri
import android.util.Log
import com.lifeops.briefing.data.NextTasksState
import java.io.IOException
import java.net.HttpURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException

private const val TAG = "RemoteCompletion"

/** The ways a FlowSavvy task can be finished; a test fakes them. */
internal interface CompletionRoutes {
    /** FlowSavvy itself. */
    fun flowSavvy(url: String, token: String, taskId: String) {
        FlowSavvyClient(url, token).completeTask(taskId)
    }

    /** The web panel, which answers with the fresh next-tasks list. */
    fun panel(url: String, token: String, taskId: String): String = httpRequest(
        url = authenticatedUrl(url, "/api/tasks/${Uri.encode(taskId)}/complete", token),
        method = "POST", requireExactCode = HttpURLConnection.HTTP_OK,
    )

    /** The signal the server picks up within a couple of minutes. */
    fun signal(taskId: String) = postNtfySignal("complete:$taskId")

    companion object : CompletionRoutes
}

/** What is set up to reach FlowSavvy with; a half-filled pair counts as none. */
internal data class CompletionAccounts(val flowSavvy: Pair<String, String>?, val panel: Pair<String, String>?) {
    companion object {
        fun of(context: Context) = CompletionAccounts(
            pair(WidgetConfigStore.getFlowSavvyBaseUrl(context), WidgetConfigStore.getFlowSavvyToken(context)),
            pair(WidgetConfigStore.getBaseUrl(context), WidgetConfigStore.getToken(context)),
        )

        private fun pair(url: String?, token: String?) = if (url != null && token != null) url to token else null
    }
}

/**
 * The one way a task that lives in FlowSavvy is finished, from the widget or the
 * Today screen: through FlowSavvy when a token is set, else the web panel, else
 * an ntfy signal. Throws [IOException] when nothing could be reached, so a tick
 * that did nothing is never shown as done.
 */
internal suspend fun completeRemoteTask(
    context: Context, taskId: String, routes: CompletionRoutes = CompletionRoutes,
    accounts: CompletionAccounts? = null,
) = withContext(Dispatchers.IO) {
    val (flowSavvy, panel) = accounts ?: CompletionAccounts.of(context)
    var failure: IOException? = null
    if (flowSavvy != null) {
        try {
            routes.flowSavvy(flowSavvy.first, flowSavvy.second, taskId)
            BriefingStore.removeTask(context, taskId)
            return@withContext
        } catch (e: IOException) {
            Log.w(TAG, "FlowSavvy did not complete $taskId", e)
            failure = e
        } catch (e: JSONException) {
            Log.w(TAG, "FlowSavvy answered $taskId with something else", e)
            failure = IOException("FlowSavvy gave an unreadable answer", e)
        }
        // The signal is public and the server's to act on; only for those who have a panel.
        if (panel == null) throw failure!!
    }
    if (panel != null) {
        try {
            val body = routes.panel(panel.first, panel.second, taskId)
            BriefingStore.persistNextTasks(context, NextTasksState.fromApiResponse(body, System.currentTimeMillis()))
            return@withContext
        } catch (e: IOException) {
            Log.w(TAG, "direct completion failed for $taskId, falling back to ntfy signal", e)
        } catch (e: JSONException) {
            // An interstitial or proxy page is no more trustworthy than no answer.
            Log.w(TAG, "direct completion returned a malformed response for $taskId", e)
        }
    }
    try {
        routes.signal(taskId)
    } catch (e: IOException) {
        throw IOException("Could not reach FlowSavvy, the panel or ntfy to complete the task", failure ?: e)
    }
    BriefingStore.removeTask(context, taskId)
}
