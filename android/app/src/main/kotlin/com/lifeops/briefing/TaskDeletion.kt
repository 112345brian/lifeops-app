package com.lifeops.briefing

import android.content.Context
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskRepository

/**
 * The one way a task on this phone is deleted by the user or a rule script, beside
 * [TaskCompletion]: nothing runs on or rings for a task that is gone.
 */
internal object TaskDeletion {
    suspend fun delete(context: Context, db: LifeOpsDatabase, id: String) {
        TaskTimers.discard(context, id)
        Pomodoro.stopped(context, id)
        Reminders.cancel(context, "deadline:$id")
        OwnedTaskRepository(db).delete(id)
        TimerNotice.sync(context, db.ownedTaskDao())
    }
}
