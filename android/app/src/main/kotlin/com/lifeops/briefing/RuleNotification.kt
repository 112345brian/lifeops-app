package com.lifeops.briefing

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.lifeops.briefing.ui.MainActivity

private const val CHANNEL = "rules"

/** The only place a rule posts a notification. False when the phone does not allow it. */
internal fun postRuleNotification(context: Context, key: String, title: String, text: String): Boolean =
    post(context, CHANNEL, "Rules", key, title, text)

/** A notification the self-hosted server pushed; see board/BoardPush.kt. */
internal fun postServerNotification(context: Context, key: String, title: String, text: String): Boolean =
    post(context, "server", "From my server", "server:$key", title, text)

private fun post(context: Context, channel: String, channelName: String, tag: String, title: String, text: String): Boolean {
    if (Build.VERSION.SDK_INT >= 33 &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
        return false
    }
    val manager = NotificationManagerCompat.from(context)
    if (!manager.areNotificationsEnabled() || !ReminderSettings.notify(context)) return false
    context.getSystemService(NotificationManager::class.java)
        .createNotificationChannel(NotificationChannel(channel, channelName, NotificationManager.IMPORTANCE_DEFAULT))
    val open = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
    )
    val notification = NotificationCompat.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(title)
        .setContentText(text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setContentIntent(open)
        .setAutoCancel(true)
        .build()
    return try {
        manager.notify(tag, 0, notification)
        true
    } catch (e: SecurityException) {
        false
    }
}
