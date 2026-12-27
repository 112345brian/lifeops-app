package com.lifeops.briefing

import android.content.Context
import com.lifeops.briefing.data.OwnedTaskRepository

/** Running timers on this phone, task id to start time. Only the start is kept, so
 * a timer survives the process; stopping turns it into a logged session. */
object TaskTimers {
    private fun prefs(context: Context) = context.getSharedPreferences("task_timers", Context.MODE_PRIVATE)

    fun all(context: Context): Map<String, Long> =
        prefs(context).all.mapNotNull { (id, at) -> (at as? Long)?.let { id to it } }.toMap()

    fun start(context: Context, id: String, now: Long = System.currentTimeMillis()) {
        val prefs = prefs(context)
        if (!prefs.contains(id)) prefs.edit().putLong(id, now).commit()
    }

    /** The session is saved before the timer is forgotten; its id is the start time,
     * so a repeat after a crash counts once. */
    suspend fun stop(
        context: Context, repository: OwnedTaskRepository, id: String, now: Long = System.currentTimeMillis(),
        /** Set to mark a portion done. */
        part: String? = null,
        /** What the session really took, when the timer was left running. */
        millis: Long? = null,
    ) {
        val started = all(context)[id] ?: return
        // A work block bounds the session, however late the stop comes.
        val spent = millis ?: (minOf(now, Pomodoro.workEndsAt(context, id) ?: now) - started)
        if (spent > 0) repository.addSession(id, "timer:$started", spent, part)
        discard(context, id)
    }

    fun discard(context: Context, id: String) {
        prefs(context).edit().remove(id).commit()
    }
}
