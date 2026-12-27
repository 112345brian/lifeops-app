package com.lifeops.briefing

import android.content.Context
import android.util.Log
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.data.ownedFits
import com.lifeops.briefing.scheduling.Fit
import com.lifeops.briefing.scheduling.howShort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException

private const val SUGGESTION_FRESH_MS = 24 * 60 * 60 * 1000L

/** What has not been announced yet, and what to remember once it has. */
internal data class LateNews(val lines: List<String>, val announced: Set<String>)

/** A task is announced once per deadline, however often it goes in and out of trouble. */
internal fun lateNews(tasks: List<OwnedTaskEntity>, fits: Map<String, Fit>, announced: Set<String>): LateNews {
    fun key(task: OwnedTaskEntity) = "${task.id}@${task.deadlineEpochMillis}"
    val open = tasks.filter { it.remainingDurationMillis > 0 }
    val short = open.filter { task -> fits[task.id]?.let { it.short && !it.overdue } == true }
    val fresh = short.filter { key(it) !in announced }.sortedBy { it.deadlineEpochMillis }
    // Finished and deleted tasks are forgotten, so the set cannot grow without end.
    val kept = announced.intersect(open.map(::key).toSet())
    return LateNews(
        fresh.map { "${it.title}, ${fits.getValue(it.id).howShort().replaceFirstChar(Char::lowercase)}" },
        kept + fresh.map(::key),
    )
}

/** Runs after each tick. Never throws: a notification must not fail the tick. */
internal suspend fun notifyWhatNeedsAttention(context: Context) = withContext(Dispatchers.IO) {
    try {
        announceLate(context)
        announceSuggestion(context)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("LateNotice", "could not notify", e)
    }
}

private suspend fun announceLate(context: Context) {
    val tasks = LifeOpsDatabase.getInstance(context).ownedTaskDao().getAll()
    val now = Instant.now()
    val busy = PhoneCalendar.busy(context, now, now.plus(Duration.ofDays(120)))
    val fits = ownedFits(tasks, planningHours(context), now, ZoneId.systemDefault(), busy)
    val prefs = context.getSharedPreferences("late_notice", Context.MODE_PRIVATE)
    val before = prefs.getStringSet("announced", emptySet()).orEmpty()
    val news = lateNews(tasks, fits, before)
    if (news.lines.isNotEmpty() &&
        !Reminders.postOnce(context, "late", news.announced.sorted().joinToString(), "Not enough time", news.lines.joinToString("\n"))
    ) {
        return
    }
    prefs.edit().putStringSet("announced", news.announced).apply()
}

/** The computer's latest suggestion, shown once. One read a tick while sync is on. */
private fun announceSuggestion(context: Context) {
    val json = JSONObject(PhoneCloud.remote(context)?.getSuggestion() ?: return)
    PhoneAsks.received(context, json)
    // With no suggestion yet the document may carry only what became of requests.
    if (!json.has("id")) return
    if (System.currentTimeMillis() - json.getLong("at") > SUGGESTION_FRESH_MS) return
    Reminders.postOnce(context, "suggestion", json.getString("id"), "Suggestion", json.getString("text"))
}
