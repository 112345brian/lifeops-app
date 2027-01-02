package com.lifeops.briefing

import android.widget.Toast
import com.lifeops.briefing.tasks.openPartsQuestion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.content.Context
import android.util.Log
import com.lifeops.briefing.availability.NotAvailableException
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import java.io.IOException
import java.util.concurrent.TimeUnit
import org.json.JSONException
import org.json.JSONObject

/*
 * Ticking a task in the widget. The row stays, struck through, with Undo. A task kept
 * on the phone is finished at once and Undo reopens it. Any other cannot be reopened
 * from here, so (as on the Today screen) it is sent once the time to undo has passed.
 */

class CompleteTaskAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val taskId = parameters[TASK_ID_KEY] ?: return
        val ticked = JustDone(taskId, parameters[TITLE_KEY].orEmpty(), parameters[INDEX_KEY] ?: 0,
            System.currentTimeMillis())
        val db = LifeOpsDatabase.getInstance(context)
        // A widget cannot ask, so a task with open parts is left for the app.
        openPartsQuestion(listOf(taskId), db.ownedTaskDao().getAll().map { it.toSync() })?.let {
            withContext(Dispatchers.Main) {
                Toast.makeText(context, "Parts still open. Finish it in LifeOps.", Toast.LENGTH_LONG).show()
            }
            return
        }
        if (completeOwnedTask(context, db, taskId)) {
            // A refused tick leaves the task open, so it is not shown as done.
            if (db.ownedTaskDao().getById(taskId)?.completed == true) {
                editJustDone(context, glanceId) { it.put(ticked) }
            }
            localTasksChanged(context)
            return
        }
        editJustDone(context, glanceId) { it.put(ticked) }
        WorkManager.getInstance(context).enqueueUniqueWork(
            sendWorkName(taskId), ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<SendTickWorker>()
                .setInitialDelay(UNDO_BEFORE_SEND_MS, TimeUnit.MILLISECONDS)
                .setInputData(workDataOf(SendTickWorker.TASK_ID to taskId))
                .build(),
        )
    }

    companion object {
        val TASK_ID_KEY = ActionParameters.Key<String>("taskId")
        val TITLE_KEY = ActionParameters.Key<String>("taskTitle")
        val INDEX_KEY = ActionParameters.Key<Int>("taskIndex")
    }
}

/** Takes back a tick: reopens a phone task, or drops the send of any other. */
class UndoTaskAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val taskId = parameters[CompleteTaskAction.TASK_ID_KEY] ?: return
        val db = LifeOpsDatabase.getInstance(context)
        val owned = db.ownedTaskDao().getById(taskId) != null
        if (owned) {
            TaskCompletion.set(context, db, taskId, false)
        } else {
            WorkManager.getInstance(context).cancelUniqueWork(sendWorkName(taskId))
        }
        editJustDone(context, glanceId) { it.remove(taskId) }
        if (owned) localTasksChanged(context)
    }
}

/** Sends a tick that was not undone. */
class SendTickWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val taskId = inputData.getString(TASK_ID) ?: return Result.success()
        // No Undo from here on: it could no longer stop the send.
        editEveryWidget(applicationContext) { all -> all.optJSONObject(taskId)?.put(SENT, true) }
        try {
            completeRemoteTask(applicationContext, taskId)
        } catch (e: IOException) {
            // Left unticked, to be tapped again.
            Log.e("SendTickWorker", "could not complete $taskId", e)
        }
        editEveryWidget(applicationContext) { it.remove(taskId) }
        return Result.success()
    }

    companion object {
        const val TASK_ID = "taskId"
    }
}

/** True when [taskId] is a phone task, which is then done. A second tap changes nothing. */
internal suspend fun completeOwnedTask(context: Context, db: LifeOpsDatabase, taskId: String): Boolean {
    if (db.ownedTaskDao().getById(taskId) == null) return false
    try {
        TaskCompletion.set(context, db, taskId, true)
    } catch (e: NotAvailableException) {
        // A widget drawn before the task was postponed; the redraw drops the row.
        Log.i("CompleteTaskAction", "$taskId: ${e.message}")
    }
    return true
}

/** How long a tick that cannot be reopened waits before it is sent. */
internal const val UNDO_BEFORE_SEND_MS = 60_000L

/** How long a ticked row stays on the widget. */
internal const val JUST_DONE_MS = 10 * 60_000L

/** A task ticked at [atMillis], [index] rows down the list. [sent] ones can no longer be undone. */
internal data class JustDone(
    val id: String, val title: String, val index: Int, val atMillis: Long, val sent: Boolean = false,
)

/** In each widget's own Glance state. */
internal val JUST_DONE_KEY = stringPreferencesKey("widgetJustDone")

private const val TITLE = "title"
private const val INDEX = "index"
private const val AT = "at"
private const val SENT = "sent"

private fun sendWorkName(taskId: String) = "widget-tick-$taskId"

private fun parseJustDone(raw: String?): JSONObject = try {
    JSONObject(raw ?: "{}")
} catch (e: JSONException) {
    JSONObject()
}

private fun JSONObject.put(done: JustDone) {
    put(done.id, JSONObject().put(TITLE, done.title).put(INDEX, done.index).put(AT, done.atMillis).put(SENT, done.sent))
}

private fun entries(all: JSONObject, nowMillis: Long): List<JustDone> = all.keys().asSequence().mapNotNull { id ->
    val entry = all.optJSONObject(id) ?: return@mapNotNull null
    JustDone(id, entry.optString(TITLE), entry.optInt(INDEX), entry.optLong(AT), entry.optBoolean(SENT))
        .takeIf { nowMillis - it.atMillis < JUST_DONE_MS }
}.toList()

/** The ticks still shown on a widget with this [state]. */
internal fun justDone(state: Preferences?, nowMillis: Long): List<JustDone> =
    entries(parseJustDone(state?.get(JUST_DONE_KEY)), nowMillis)

/** [tasks] with each ticked one that has left the list put back where it was. */
internal fun withJustDone(tasks: List<NextTask>, done: List<JustDone>): List<NextTask> {
    val all = tasks.toMutableList()
    for (one in done.sortedBy { it.index }) {
        if (all.none { it.id == one.id }) {
            all.add(one.index.coerceIn(0, all.size), NextTask(one.id, one.title, null))
        }
    }
    return all
}

/** For the widget to lay out with, so the row stays even when it was the last task. */
internal fun NextTasksState.keepingTicked(state: Preferences?): NextTasksState =
    copy(tasks = withJustDone(tasks, justDone(state, System.currentTimeMillis())))

/** Changes one widget's ticks, drops the old ones and draws it again. */
private suspend fun editJustDone(context: Context, glanceId: GlanceId, change: (JSONObject) -> Unit) {
    updateAppWidgetState(context, glanceId) { prefs ->
        val all = parseJustDone(prefs[JUST_DONE_KEY])
        change(all)
        val kept = JSONObject()
        entries(all, System.currentTimeMillis()).forEach { kept.put(it) }
        prefs[JUST_DONE_KEY] = kept.toString()
    }
    BriefingWidget().update(context, glanceId)
}

private suspend fun editEveryWidget(context: Context, change: (JSONObject) -> Unit) {
    GlanceAppWidgetManager(context).getGlanceIds(BriefingWidget::class.java)
        .forEach { editJustDone(context, it, change) }
}
