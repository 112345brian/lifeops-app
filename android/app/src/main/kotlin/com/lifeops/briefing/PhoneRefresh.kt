package com.lifeops.briefing

import android.content.Context
import com.lifeops.briefing.ai.AiSettings
import com.lifeops.briefing.ai.Refresher
import com.lifeops.briefing.ai.judgePrompt
import com.lifeops.briefing.ai.provider
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.data.tasteSettings
import com.lifeops.briefing.taste.tasteNote
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** Refresh on the phone: fresh data, then the chosen model judges it. */
object PhoneRefresh {
    /** Lives with the process, so leaving the screen does not cut a run off. */
    val refresher = Refresher()

    fun start(context: Context, ai: AiSettings) {
        val app = context.applicationContext
        refresher.start(
            reload = {
                TodayRepository.forceRefresh(app)
                TaskSync.syncIfConfigured(app)
            },
            judge = {
                val tasks = LifeOpsDatabase.getInstance(app).ownedTaskDao().getAll().map { it.toSync() }
                val now = Instant.now()
                val zone = ZoneId.systemDefault()
                // Without the calendar permission the tasks are still judged.
                val events = runCatching { PhoneCalendar.events(app, now, now.plus(Duration.ofDays(7)), zone) }
                    .getOrDefault(emptyList())
                val taste = tasteNote(LifeOpsDatabase.getInstance(app).tasteSettings())
                ai.provider().complete(judgePrompt(tasks, events, now, zone) + taste, 400)
            },
            keep = { it.save(app.filesDir) },
        )
    }
}
