package com.lifeops.briefing

import android.content.Context
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.tasks.TaskTree

/**
 * The one way a task on this phone is deleted by the user or a rule script, beside
 * [TaskCompletion]: nothing runs on or rings for a task that is gone.
 */
internal object TaskDeletion {
    /** Its subtasks, at any depth, go with it. */
    suspend fun delete(context: Context, db: LifeOpsDatabase, id: String) {
        val tree = TaskTree(db.ownedTaskDao().getAll().map { it.toSync() })
        for (gone in tree.descendants(id) + id) {
            TaskTimers.discard(context, gone)
            Pomodoro.stopped(context, gone)
            Reminders.cancel(context, "deadline:$gone")
            OwnedTaskRepository(db).delete(gone)
        }
        TimerNotice.sync(context, db.ownedTaskDao())
    }
}
