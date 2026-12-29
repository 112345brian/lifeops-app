package com.lifeops.briefing

import com.lifeops.briefing.ai.summaryLine
import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.coroutines.cancellation.CancellationException

private const val SUGGESTION_FRESH_MS = 24 * 60 * 60 * 1000L

/** Late tasks are announced by [DeadlineReminders]. Never throws: a notification must not fail the tick. */
internal suspend fun notifyWhatNeedsAttention(context: Context) = withContext(Dispatchers.IO) {
    try {
        announceSuggestion(context)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("LateNotice", "could not notify", e)
    }
}

/** The computer's latest suggestion, shown once. One read a tick while sync is on. */
private fun announceSuggestion(context: Context) {
    val json = JSONObject(PhoneCloud.remote(context)?.getSuggestion() ?: return)
    PhoneAsks.received(context, json)
    // With no suggestion yet the document may carry only what became of requests.
    if (!json.has("id")) return
    if (System.currentTimeMillis() - json.getLong("at") > SUGGESTION_FRESH_MS) return
    val line = summaryLine(json.getString("text")) ?: return
    Reminders.postOnce(context, "suggestion", json.getString("id"), "Suggestion", line)
}
