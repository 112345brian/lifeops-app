package com.lifeops.briefing

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.lifeops.briefing.ai.AiProvider
import com.lifeops.briefing.ai.provider
import com.lifeops.briefing.daily.DailyBriefing
import com.lifeops.briefing.daily.HttpDownload
import com.lifeops.briefing.daily.Made
import com.lifeops.briefing.daily.NewsFile
import com.lifeops.briefing.daily.NewsSettings
import com.lifeops.briefing.daily.edited
import com.lifeops.briefing.daily.agenda
import com.lifeops.briefing.daily.historyFromJson
import com.lifeops.briefing.daily.historyToJson
import com.lifeops.briefing.daily.isDailyDue
import com.lifeops.briefing.daily.makeBriefing
import com.lifeops.briefing.daily.notificationText
import com.lifeops.briefing.daily.webReader
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.scheduling.mergeCalendar
import com.lifeops.briefing.ui.DailyBriefingActivity
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What this phone keeps for the daily briefing. The Guardian key is with the other keys. */
internal object DailyBriefingStore {
    private fun prefs(context: Context) = context.getSharedPreferences("lifeops_daily_briefing", Context.MODE_PRIVATE)

    fun settings(context: Context) = NewsSettings.fromJson(prefs(context).getString("settings", null))

    /** The settings, for one writer at a time: a screen and the sync both change them. */
    fun news(context: Context) = object : NewsFile {
        override fun update(change: (NewsSettings) -> NewsSettings) = synchronized(DailyBriefingStore) {
            val old = settings(context)
            val next = change(old)
            if (next != old) prefs(context).edit().putString("settings", next.toJson()).apply()
        }
    }

    /** Keeps what a screen changed from [before] to [after]. */
    fun edit(context: Context, before: NewsSettings, after: NewsSettings) =
        news(context).update { it.edited(before, after, System.currentTimeMillis()) }

    fun latest(context: Context): DailyBriefing? = DailyBriefing.fromJson(prefs(context).getString("latest", null))

    fun history(context: Context) = historyFromJson(prefs(context).getString("history", null))

    fun keep(context: Context, made: Made) = prefs(context).edit()
        .putString("latest", made.briefing.toJson())
        .putString("history", historyToJson(made.history))
        .apply()

    fun delivered(context: Context): String? = prefs(context).getString("delivered", null)

    fun markDelivered(context: Context, date: String) = prefs(context).edit().putString("delivered", date).apply()

    fun notified(context: Context): String? = prefs(context).getString("notified", null)

    fun markNotified(context: Context, date: String) = prefs(context).edit().putString("notified", date).apply()
}

private val building = Mutex()

/** Reads the sources and this phone's tasks and calendar, and keeps the result. */
internal suspend fun buildDailyBriefing(context: Context, now: Instant = Instant.now()): Made = building.withLock {
    withContext(Dispatchers.IO) {
        val zone = ZoneId.systemDefault()
        val today = now.atZone(zone).toLocalDate()
        val tasks = LifeOpsDatabase.getInstance(context).ownedTaskDao().getAll().map { it.toSync() }
        val phone = runCatching {
            PhoneCalendar.events(
                context, today.atStartOfDay(zone).toInstant(), today.plusDays(7).atStartOfDay(zone).toInstant(), zone,
            )
        }.getOrDefault(emptyList())
        val remote = BriefingStore.read(context).nextTasks?.upcoming.orEmpty()
        val mine = agenda(
            tasks, mergeCalendar(phone, remote), planningHours(context),
            runCatching { upcomingBusy(context) }.getOrDefault(emptyList()), now, zone,
        )
        val settings = DailyBriefingStore.settings(context)
        val ai = WidgetConfigStore.getAiSettings(context)
        var model: AiProvider? = null
        if (AiUses.load(context).briefing && ai.ready) {
            // A model that cannot be set up is said in the briefing, not thrown.
            model = runCatching { ai.provider(readTimeoutMs = 90_000) }.getOrElse { failure ->
                AiProvider { _, _ -> throw failure }
            }
        }
        val reader = webReader(
            HttpDownload, WidgetConfigStore.getGuardianKey(context), now,
            weekly = today.dayOfWeek == settings.weeklyDay,
        )
        makeBriefing(settings, mine, reader, DailyBriefingStore.history(context), model, now, zone)
            .also { DailyBriefingStore.keep(context, it) }
    }
}

/**
 * Called on every compute tick: delivers once a day from the set time on. While
 * no source answers it keeps trying, having announced the day's own lines once.
 */
internal suspend fun runDailyBriefingIfDue(context: Context, now: LocalDateTime) {
    val settings = DailyBriefingStore.settings(context)
    if (!settings.deliver || !isDailyDue(now, settings.minuteOfDay, DailyBriefingStore.delivered(context))) return
    // A later tick makes and announces it, once the quiet is over.
    val zone = ZoneId.systemDefault()
    if (ReminderSettings.quietUntil(context, now.atZone(zone).toInstant(), zone) != null) return
    try {
        val made = buildDailyBriefing(context)
        val date = now.toLocalDate().toString()
        if (DailyBriefingStore.notified(context) != date && announce(context, notificationText(made.briefing))) {
            DailyBriefingStore.markNotified(context, date)
        }
        if (!made.nothingLoaded) DailyBriefingStore.markDelivered(context, date)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Never the message: it could quote a feed address with a key in it.
        Log.e("DailyBriefing", "briefing failed: ${e.javaClass.simpleName}")
    }
}

private const val CHANNEL = "daily_briefing"

/** False when the phone will not show it, so that a later tick tries again. */
private fun announce(context: Context, text: String): Boolean {
    context.getSystemService(NotificationManager::class.java)
        .createNotificationChannel(NotificationChannel(CHANNEL, "Daily briefing", NotificationManager.IMPORTANCE_DEFAULT))
    val manager = NotificationManagerCompat.from(context)
    if (!manager.areNotificationsEnabled()) return false
    val open = PendingIntent.getActivity(
        context, 0, Intent(context, DailyBriefingActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    val notification = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle("Today")
        .setContentText(text.substringBefore('\n'))
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setContentIntent(open)
        .setAutoCancel(true)
        .build()
    return try {
        manager.notify(CHANNEL, 0, notification)
        true
    } catch (e: SecurityException) {
        false
    }
}
