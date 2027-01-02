package com.lifeops.briefing

import java.time.Instant
import java.time.ZoneId
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.ui.MainActivity
import com.lifeops.briefing.ui.dollars
import java.time.LocalDateTime
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The phone's costs that have a time or a date. */
internal suspend fun phoneDatedCosts(context: Context, now: LocalDateTime = LocalDateTime.now()): List<PlannedCost> =
    withContext(Dispatchers.IO) {
        val tasks = LifeOpsDatabase.getInstance(context).ownedTaskDao().getAll().map { it.toSync() }
        datedCosts(PhoneCosts.file(context).values(), tasks, now)
    }

/** What the notification may say. With no [amount], no figure appears anywhere in it. */
internal data class TonightText(val title: String, val lockedTitle: String, val body: String)

internal fun tonightText(shown: Tonight, amount: Boolean) = TonightText(
    title = if (amount) "${shown.title}: ${dollars(shown.dollars)}" else shown.title,
    lockedTitle = shown.title,
    body = shown.events.joinToString("\n") { if (amount) "${it.title} · ${dollars(it.dollars)}" else it.title },
)

/**
 * The same line as a notification, only when the user turned it on. The amount
 * is a second switch, and even then a locked screen is told to hide it.
 */
internal object TonightNotice {
    private const val CHANNEL = "lifeops_budget"
    private const val KEY = "tonight"
    private const val PREFS = "lifeops_budget"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun on(context: Context) = prefs(context).getBoolean("on", false)

    fun amount(context: Context) = prefs(context).getBoolean("amount", false)

    fun setOn(context: Context, value: Boolean) = prefs(context).edit().putBoolean("on", value).remove("posted").apply()

    fun setAmount(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("amount", value).remove("posted").apply()

    /** Posts, updates or takes down. Never throws. */
    suspend fun sync(context: Context) {
        try {
            val manager = NotificationManagerCompat.from(context)
            val shown = if (on(context)) tonight(phoneDatedCosts(context), LocalDateTime.now()) else null
            if (shown == null) {
                manager.cancel(KEY, 0)
                prefs(context).edit().remove("posted").apply()
                return
            }
            // Once for the same events and sum, so a swiped-away one stays away.
            val instance = "${shown.events.joinToString { "${it.item} ${it.day}" }} ${shown.dollars}".hashCode()
            if (prefs(context).contains("posted") && prefs(context).getInt("posted", 0) == instance) return
            if (!manager.areNotificationsEnabled()) return
            // Posted by a later sync, once the quiet is over.
            if (ReminderSettings.quietUntil(context, Instant.now(), ZoneId.systemDefault()) != null) return
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Event budget", NotificationManager.IMPORTANCE_DEFAULT),
            )
            val text = tonightText(shown, amount(context))
            val open = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val locked = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(text.lockedTitle)
                .build()
            val notification = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(text.title)
                .setContentText(text.body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text.body))
                .setContentIntent(open)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(locked)
                .setOnlyAlertOnce(true)
                .build()
            manager.notify(KEY, 0, notification)
            prefs(context).edit().putInt("posted", instance).apply()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            // Permission taken back meanwhile.
        } catch (e: Exception) {
            // The kind only: a message could quote a cost.
            Log.w("TonightNotice", "could not show: ${e.javaClass.simpleName}")
        }
    }
}
