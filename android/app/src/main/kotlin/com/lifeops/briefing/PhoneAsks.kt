package com.lifeops.briefing

import android.content.Context
import com.lifeops.briefing.ai.Suggestion
import com.lifeops.briefing.sync.Ask
import com.lifeops.briefing.sync.AskState
import com.lifeops.briefing.sync.AskStatus
import com.lifeops.briefing.sync.askStatuses
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

private const val KEPT = 10
/** Past this an unanswered request is no longer looked for. */
private const val LOOKED_FOR_MS = 2 * 60 * 60 * 1000L
/** Steps stay worth having for a day. */
private const val STEPS_LOOKED_FOR_MS = 24 * 60 * 60 * 1000L

/** One request made on this phone and what the computer last said about it. */
data class Asked(val ask: Ask, val status: AskStatus? = null)

/** The phone's requests to the computer; kept so an answer is still there after a restart. */
object PhoneAsks {
    private val state = MutableStateFlow<List<Asked>?>(null)

    private fun prefs(context: Context) = context.getSharedPreferences("phone_asks", Context.MODE_PRIVATE)

    private val latest = MutableStateFlow<Suggestion?>(null)

    /** The latest suggestion, from Refresh here or from the computer, for Today's sign. */
    fun update(context: Context): StateFlow<Suggestion?> {
        if (latest.value == null) reread(context)
        return latest
    }

    fun reread(context: Context) {
        latest.value = Suggestion.load(context.filesDir)
    }

    fun all(context: Context): StateFlow<List<Asked>?> {
        if (state.value == null) state.value = load(context)
        return state
    }

    private fun load(context: Context): List<Asked> = runCatching {
        val array = JSONArray(prefs(context).getString("asks", "[]"))
        (0 until array.length()).mapNotNull { i ->
            val o = array.getJSONObject(i)
            val ask = Ask.parse(o.getString("ask")) ?: return@mapNotNull null
            Asked(ask, askStatuses(o.optJSONArray("status")).firstOrNull())
        }
    }.getOrDefault(emptyList())

    @Synchronized
    private fun save(context: Context, asks: List<Asked>) {
        val kept = asks.takeLast(KEPT)
        prefs(context).edit().putString("asks", JSONArray(kept.map { asked ->
            JSONObject().put("ask", asked.ask.toLine())
                .put("status", JSONArray(listOfNotNull(asked.status).map { it.toJson() }))
        }).toString()).apply()
        state.value = kept
    }

    /**
     * Sends the tasks first, so the computer judges what is on this phone now; with
     * [breakdown], also the attachments still waiting here.
     */
    suspend fun send(context: Context, task: String?, breakdown: Boolean = false, estimate: Boolean = false) =
        withContext(Dispatchers.IO) {
        val ask = Ask.new(task, breakdown = breakdown, estimate = estimate)
        save(context, load(context) + Asked(ask))
        TaskSync.syncIfConfigured(context)
        val problem = try {
            if (breakdown) PhoneBreakdowns.flush(context)
            val remote = PhoneCloud.remote(context)
            if (remote == null) "Sync is off." else null.also { remote.ask(ask) }
        } catch (e: IOException) {
            e.message ?: "Could not send"
        }
        problem?.let { record(context, listOf(AskStatus(ask.id, AskState.FAILED, ask.at, it, task))) }
    }

    /** One read, and only while a request is still open. */
    suspend fun refresh(context: Context, now: Long = System.currentTimeMillis()) = withContext(Dispatchers.IO) {
        val open = load(context).any {
            it.status?.finished != true && now - it.ask.at < if (it.ask.breakdown) STEPS_LOOKED_FOR_MS else LOOKED_FOR_MS
        }
        if (!open) {
            // Still redraws, so that silence turns into "computer off" on screen.
            return@withContext
        }
        runCatching { PhoneCloud.remote(context)?.getSuggestion()?.let { received(context, JSONObject(it)) } }
        Unit
    }

    /** Takes in the computer's document. */
    fun received(context: Context, outbox: JSONObject) {
        PhoneBreakdowns.received(context, outbox)
        // The computer's suggestion is kept where Refresh puts its own.
        Suggestion.parse(outbox.toString())?.saveIfNewer(context.filesDir)
        reread(context)
        record(context, askStatuses(outbox.optJSONArray("asks")))
    }

    private fun record(context: Context, statuses: List<AskStatus>) {
        if (statuses.isEmpty()) return
        val byId = statuses.associateBy { it.id }
        val before = load(context)
        val after = before.map { asked -> byId[asked.ask.id]?.let { asked.copy(status = it) } ?: asked }
        // An answer notifies as the suggestion; a request that ended without one says so here.
        after.filter { it.status?.state == AskState.FAILED && before.any { b -> b.ask.id == it.ask.id && b.status?.finished != true } }
            .forEach { Reminders.postOnce(context, "ask", it.ask.id, "Claude did not answer", it.status!!.text) }
        if (after != before) save(context, after)
    }
}
