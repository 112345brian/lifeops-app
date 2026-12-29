package com.lifeops.briefing

import com.lifeops.briefing.ai.Suggestion
import com.lifeops.briefing.ai.pressedTasks
import com.lifeops.briefing.ai.summaryLine
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.ownedFits
import java.time.Instant
import java.time.ZoneId
import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.coroutines.cancellation.CancellationException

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
private suspend fun announceSuggestion(context: Context) {
    val json = JSONObject(PhoneCloud.remote(context)?.getSuggestion() ?: return)
    PhoneAsks.received(context, json)
    // With no suggestion yet the document may carry only what became of requests.
    if (!json.has("id")) return
    val suggestion = Suggestion.parse(json.toString()) ?: return
    // Told only while the sign would still show it.
    val tasks = LifeOpsDatabase.getInstance(context).ownedTaskDao().getAll()
    val now = Instant.now()
    val zone = ZoneId.systemDefault()
    val busy = runCatching { upcomingBusy(context) }.getOrDefault(emptyList())
    val fits = ownedFits(tasks, planningHours(context), now, zone, busy)
    if (!suggestion.current(pressedTasks(tasks.map { it.toSync() }, fits), now.toEpochMilli(), zone)) return
    val line = summaryLine(suggestion.text) ?: return
    Reminders.postOnce(context, "suggestion", suggestion.id, "Suggestion", line)
}
