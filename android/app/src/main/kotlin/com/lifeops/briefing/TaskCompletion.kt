package com.lifeops.briefing

import android.content.Context
import com.lifeops.briefing.availability.requireCanFinish
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.OwnedTaskRepository

/**
 * The one way a task on this phone is finished or reopened: the widget, Today,
 * the Tasks screen and rule scripts all come here.
 */
internal object TaskCompletion {
    /** The running time is logged first; a repeating task gets its next instance. */
    suspend fun set(context: Context, db: LifeOpsDatabase, id: String, completed: Boolean): OwnedTaskEntity {
        val repository = OwnedTaskRepository(db)
        // Refused before the running time is touched.
        if (completed) {
            val all = db.ownedTaskDao().getAll().map { it.toSync() }
            all.find { it.id == id }?.let { requireCanFinish(it, System.currentTimeMillis(), all) }
        }
        if (completed) TaskTimers.stop(context, repository, id)
        val task = repository.setCompleted(id, completed)
        if (completed) {
            Pomodoro.stopped(context, id)
            Reminders.cancel(context, "deadline:$id")
            TimerNotice.sync(context, db.ownedTaskDao())
        }
        return task
    }

    /** For tasks that arrived already done, or were deleted on the computer or by a
     * rule: whatever still runs for them stops. Part of [ReminderOutputs.sync]. */
    suspend fun settle(context: Context, db: LifeOpsDatabase) {
        // Stopping the timer of a task that is gone just drops it.
        val done = TaskTimers.all(context).keys.filter { db.ownedTaskDao().getById(it)?.completed != false }
        if (done.isEmpty()) return
        val repository = OwnedTaskRepository(db)
        done.forEach {
            TaskTimers.stop(context, repository, it)
            Pomodoro.stopped(context, it)
        }
        TimerNotice.sync(context, db.ownedTaskDao())
    }
}
