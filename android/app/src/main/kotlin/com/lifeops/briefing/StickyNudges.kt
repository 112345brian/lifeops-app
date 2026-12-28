package com.lifeops.briefing

import android.content.Context
import org.json.JSONObject
import java.time.LocalDate

/**
 * Nudges raised outside the tick's own computation (weekly digest, gym alert).
 * The tick rebuilds [BriefingState.nudges] from scratch, so these are kept here
 * until their last day and added back every time.
 */
internal object StickyNudges {
    const val GYM = "gym_alert"
    const val DIGEST = "digest"
    private const val PREFS = "lifeops_sticky_nudges"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun read(context: Context, key: String): Pair<String, LocalDate>? = runCatching {
        val o = JSONObject(prefs(context).getString(key, null)!!)
        o.getString("text") to LocalDate.parse(o.getString("until"))
    }.getOrNull()

    fun set(context: Context, key: String, text: String, until: LocalDate) {
        if (text.isBlank()) return clear(context, key)
        prefs(context).edit()
            .putString(key, JSONObject().put("text", text).put("until", until.toString()).toString())
            .apply()
    }

    fun clear(context: Context, key: String) {
        prefs(context).edit().remove(key).apply()
    }

    /** Text of every nudge still current on [today]. */
    fun active(context: Context, today: LocalDate): List<String> =
        listOf(GYM, DIGEST).mapNotNull { key -> read(context, key)?.takeIf { it.second >= today }?.first }

    /** Sets (or, with null [text], clears) a nudge and shows the change everywhere now. */
    suspend fun publish(context: Context, key: String, text: String?, until: LocalDate) {
        val old = read(context, key)?.first
        if (text == null) clear(context, key) else set(context, key, text, until)
        if (text == null && old == null) return
        BriefingStore.updateBriefing(context) { current ->
            val nudges = current.nudges.filterNot { it == old || it == text } + listOfNotNull(text)
            current.copy(nudges = nudges) // StickyNudges
        }
    }
}

/** Shows or withdraws the gym floor alert, and announces each wording once a day. */
internal suspend fun publishGymPlanAlert(context: Context, alert: GymAlert, today: LocalDate) {
    if (alert.level == AlertLevel.NONE) {
        StickyNudges.publish(context, StickyNudges.GYM, null, today)
        Reminders.cancel(context, StickyNudges.GYM)
        return
    }
    StickyNudges.publish(context, StickyNudges.GYM, alert.text, today)
    // A refused post is not recorded, so the next tick tries again.
    Reminders.postOnce(context, StickyNudges.GYM, "$today|${alert.text}", "Gym", alert.text)
}
