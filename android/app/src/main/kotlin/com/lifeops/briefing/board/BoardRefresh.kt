package com.lifeops.briefing.board

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.glance.appwidget.updateAll
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val PERIODIC = "lifeops_board_refresh"
private const val NOW = "lifeops_board_refresh_now"
private const val FORCE = "force"

/**
 * Keeps scheduled widgets on time: an alarm at the next moment a board can change (so the 5 pm
 * scene appears at 5 pm), and a 15-minute job for what no clock announces (place, tasks, news).
 */
object BoardRefresh {
    fun placed(context: Context): List<Int> = AppWidgetManager.getInstance(context)
        ?.getAppWidgetIds(ComponentName(context, BoardWidgetReceiver::class.java))?.toList().orEmpty()

    fun start(context: Context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<BoardRefreshWorker>(15, TimeUnit.MINUTES).build(),
        )
        soon(context)
    }

    fun soon(context: Context, force: Boolean = false) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            NOW, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<BoardRefreshWorker>().setInputData(workDataOf(FORCE to force)).build(),
        )
    }

    fun stop(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
        context.getSystemService(AlarmManager::class.java)?.cancel(alarm(context))
    }

    /** Draws placed widgets again from what is already on the phone. */
    suspend fun redraw(context: Context) {
        BoardStore.changed()
        // Called from task, habit and calendar changes, which must not fail for a widget.
        try {
            val boards = shown(context)
            if (boards.isEmpty()) return
            BoardWidget().updateAll(context)
            // What changed may have moved the next change.
            schedule(context, boards)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("BoardRefresh", "could not redraw the scheduled widgets", e)
        }
    }

    private fun shown(context: Context): List<Board> =
        placed(context).map { BoardStore.board(context, BoardStore.boardFor(context, it)) }.distinct()

    suspend fun run(context: Context, force: Boolean = false) {
        val boards = shown(context)
        if (boards.isEmpty()) return stop(context)
        BoardData.pull(context)
        if (boards.any { it.looksAtPlace() }) BoardData.locate(context)
        for (board in boards) {
            // Weather first: a condition may depend on it even when no block shows it.
            if (board.looksAtWeather()) BoardData.fetch(context, listOf(Block(Block.Content.Weather)))
            val (_, blocks) = BoardData.resolver.active(board, BoardData.moment(context))
            BoardData.fetch(context, blocks, force)
        }
        redraw(context)
    }

    suspend fun schedule(context: Context, boards: List<Board>) {
        val moment = BoardData.moment(context)
        val next = boards.map {
            BoardSchedule.nextWake(it, moment, BoardData.resolver.active(it, moment).second)
        }.minOrNull() ?: return
        set(context, next)
    }

    private fun set(context: Context, at: LocalDateTime) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val millis = alarmMillis(at, ZoneId.systemDefault(), System.currentTimeMillis())
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
        if (exact) manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, alarm(context))
        else manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, alarm(context))
    }

    /**
     * In the hour the clocks repeat, the first reading of [at] may be past: an alarm there would
     * fire at once, over and over.
     */
    internal fun alarmMillis(at: LocalDateTime, zone: ZoneId, now: Long): Long {
        val zoned = at.atZone(zone)
        var millis = zoned.toInstant().toEpochMilli()
        if (millis <= now) millis = zoned.withLaterOffsetAtOverlap().toInstant().toEpochMilli()
        return maxOf(millis, now + 5_000)
    }

    private fun alarm(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, BoardAlarmReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun Board.conditions(): List<Condition> {
        fun flat(c: Condition?): List<Condition> = when (c) {
            null -> emptyList()
            is Condition.All -> c.of.flatMap(::flat)
            is Condition.Any -> c.of.flatMap(::flat)
            is Condition.Not -> flat(c.of)
            else -> listOf(c)
        }
        return scenes.filter { it.enabled }.flatMap { s -> flat(s.condition) + s.blocks.flatMap { flat(it.showIf) } }
    }

    // Fetching takes "here" in any case, so locating must too.
    private fun here(end: String) = end.equals(HERE, ignoreCase = true)

    internal fun Board.looksAtPlace(): Boolean =
        conditions().any { it is Condition.Near || it is Condition.Script } || hasScriptBlock() ||
            scenes.any { s -> s.blocks.any { (it.content as? Block.Content.Commute)?.let { c -> here(c.from) || here(c.to) } == true } }

    internal fun Board.looksAtWeather(): Boolean =
        conditions().any { it is Condition.Weather || it is Condition.Script } || hasScriptBlock() ||
            shownContent().any { it is Block.Content.Text && ("{temp}" in it.text || "{condition}" in it.text) }

    private fun Board.shownContent() = scenes.filter { it.enabled }.flatMap { s -> s.blocks.map { it.content } }

    private fun Board.hasScriptBlock() = shownContent().any { it is Block.Content.Script }
}

class BoardRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        BoardRefresh.run(applicationContext, inputData.getBoolean(FORCE, false))
        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e("BoardRefresh", "refresh failed", e)
        Result.failure()
    }
}

/** The scene alarm, and everything that drops alarms or moves the clock. */
class BoardAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (BoardRefresh.placed(context).isEmpty()) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // The new scene at once from what the phone has; the job then fetches.
                withTimeoutOrNull(8_000) { BoardRefresh.redraw(context.applicationContext) }
            } catch (e: Exception) {
                Log.w("BoardRefresh", "redraw failed", e)
            } finally {
                BoardRefresh.soon(context.applicationContext)
                pending.finish()
            }
        }
    }
}
