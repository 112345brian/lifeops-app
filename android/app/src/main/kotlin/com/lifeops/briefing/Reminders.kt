package com.lifeops.briefing

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.lifeops.briefing.ui.MainActivity
import java.time.Instant
import java.time.ZoneId

/**
 * The one place this app posts notifications. Each [postOnce] key remembers the
 * due instance it last announced, so the 15-minute tick does not repeat itself.
 */
internal object Reminders {
    const val CHANNEL_ID = "lifeops_reminders"
    private const val PREFS = "lifeops_reminders"
    private const val ASKED = "asked_notification_permission"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun ensureChannel(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Reminders", NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    /**
     * True when [instance] has been announced, now or earlier. False when the
     * phone would not show it (no permission, or blocked): nothing is recorded
     * then, so it is posted once notifications are allowed. Quiet hours at [at]
     * refuse the same way, so a later tick posts it. The Pomodoro, a timer the
     * user started, is held by neither setting.
     */
    fun postOnce(
        context: Context, key: String, instance: String, title: String, text: String,
        action: NotificationCompat.Action? = null,
        more: List<NotificationCompat.Action> = emptyList(),
        at: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        if (prefs(context).getString(key, null) == instance) return true
        if (key != Pomodoro.KEY &&
            (!ReminderSettings.notify(context) || ReminderSettings.quietUntil(context, at, zone) != null)
        ) {
            return false
        }
        ensureChannel(context)
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return false
        val channel = context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL_ID)
        if (channel?.importance == NotificationManager.IMPORTANCE_NONE) return false
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .apply { (listOfNotNull(action) + more).forEach(::addAction) }
            .build()
        try {
            manager.notify(key, 0, notification)
        } catch (e: SecurityException) {
            return false
        }
        prefs(context).edit().putString(key, instance).apply()
        return true
    }

    /** Takes a notification off the shade without forgetting it was sent. */
    fun cancel(context: Context, key: String) {
        NotificationManagerCompat.from(context).cancel(key, 0)
    }

    /** The keys of the reminders now on the shade. */
    fun posted(context: Context): List<String> = context.getSystemService(NotificationManager::class.java)
        .activeNotifications.filter { it.notification.channelId == CHANNEL_ID }.mapNotNull { it.tag }

    /** Clears reminder and rule notifications. The timer and Pomodoro stay. */
    fun dismissAll(context: Context) {
        context.getSystemService(NotificationManager::class.java).activeNotifications
            .filter { it.notification.channelId.let { c -> c == CHANNEL_ID || c == "rules" } && it.tag != Pomodoro.KEY }
            .forEach { NotificationManagerCompat.from(context).cancel(it.tag, it.id) }
    }

    /** Lets the same instance be posted again. */
    fun forget(context: Context, key: String) {
        prefs(context).edit().remove(key).apply()
    }

    /** Asks for POST_NOTIFICATIONS (Android 13+) the first time the app is opened. */
    fun requestPermissionOnce(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val prefs = prefs(activity)
        if (prefs.getBoolean(ASKED, false)) return
        prefs.edit().putBoolean(ASKED, true).apply()
        ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }
}
