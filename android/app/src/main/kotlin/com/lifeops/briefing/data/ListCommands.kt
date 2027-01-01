package com.lifeops.briefing.data

import android.content.Context
import com.lifeops.briefing.TaskDeletion
import com.lifeops.briefing.toSync
import com.lifeops.briefing.lists.ListAction
import com.lifeops.briefing.lists.listEdit

/** Carries out [action] on the phone's tasks and synced settings; true if anything
 * changed, so that the caller can then call localTasksChanged. */
suspend fun applyList(context: Context, db: LifeOpsDatabase, action: ListAction): Boolean {
    val stored = db.hourSettingDao().getAll().associate { it.key to it.value }
    val edit = listEdit(action, stored, db.ownedTaskDao().getAll().map { it.toSync() })
    if (edit.tasks.isEmpty() && edit.delete.isEmpty() && edit.settings.isEmpty()) return false
    val repository = OwnedTaskRepository(db)
    edit.tasks.forEach { (id, change) -> repository.change(id, change) }
    edit.delete.forEach { TaskDeletion.delete(context, db, it) }
    val stamp = edit.stamp
    if (stamp == null) db.setHourSettings(edit.settings) else db.setHourSettings(edit.settings, stamp)
    return true
}
