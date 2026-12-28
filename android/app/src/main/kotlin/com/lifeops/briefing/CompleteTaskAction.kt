package com.lifeops.briefing

import android.content.Context
import android.util.Log
import com.lifeops.briefing.availability.NotAvailableException
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import com.lifeops.briefing.data.LifeOpsDatabase
import java.io.IOException

/**
 * Fired when the user taps a task's checkbox in the widget. A task kept on the
 * phone is finished here and never sent anywhere; any other goes through
 * [completeRemoteTask].
 */
class CompleteTaskAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val taskId = parameters[TASK_ID_KEY] ?: return
        if (completeOwnedTask(context, LifeOpsDatabase.getInstance(context), taskId)) {
            localTasksChanged(context)
            return
        }
        try {
            completeRemoteTask(context, taskId)
        } catch (e: IOException) {
            // Left unticked, to be tapped again.
            Log.e("CompleteTaskAction", "could not complete $taskId", e)
        }
    }

    companion object {
        val TASK_ID_KEY = ActionParameters.Key<String>("taskId")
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
