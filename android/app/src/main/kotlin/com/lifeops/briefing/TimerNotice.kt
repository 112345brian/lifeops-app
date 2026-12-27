package com.lifeops.briefing

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.app.NotificationCompat
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskDao
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.ui.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** An ongoing notification with Stop for each running timer. */
object TimerNotice {
    private const val CHANNEL = "timer"
    private const val ACTION_STOP = "com.lifeops.briefing.TIMER_STOP"
    private const val SCHEME = "lifeops-timer"

    /** Makes the notifications match the running timers. Never throws. */
    suspend fun sync(
        context: Context, dao: OwnedTaskDao = LifeOpsDatabase.getInstance(context).ownedTaskDao(),
    ) = withContext(Dispatchers.IO) {
        try {
            val manager = context.getSystemService(NotificationManager::class.java)
            val running = TaskTimers.all(context).mapNotNull { (id, at) -> dao.getById(id)?.let { Triple(id, at, it.title) } }
            val ids = running.map { it.first }.toSet()
            manager.activeNotifications.filter { it.notification.channelId == CHANNEL && it.tag !in ids }
                .forEach { manager.cancel(it.tag, it.id) }
            if (running.isEmpty()) return@withContext
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Timer", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            running.forEach { (id, at, title) ->
                val stop = PendingIntent.getBroadcast(
                    context, 0,
                    Intent(context, TimerStopReceiver::class.java).setAction(ACTION_STOP).setData(Uri.fromParts(SCHEME, id, null)),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                manager.notify(id, 0, NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_popup_reminder)
                    .setContentTitle(title).setContentText("Timing")
                    .setWhen(at).setShowWhen(true).setUsesChronometer(true)
                    .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
                    .addAction(0, "Stop", stop)
                    .build())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("TimerNotice", "could not show the timer", e)
        }
    }

    /** What Stop on the notification does. */
    internal suspend fun stop(context: Context, id: String) {
        TaskTimers.stop(context, OwnedTaskRepository(LifeOpsDatabase.getInstance(context)), id)
        Pomodoro.stopped(context, id)
        sync(context)
        localTasksChanged(context)
    }
}

class TimerStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.data?.schemeSpecificPart ?: return
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                TimerNotice.stop(app, id)
            } catch (e: Exception) {
                Log.w("TimerNotice", "could not stop", e)
            } finally {
                pending.finish()
            }
        }
    }
}
