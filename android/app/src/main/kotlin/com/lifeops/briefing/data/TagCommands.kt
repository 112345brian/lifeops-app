package com.lifeops.briefing.data

import android.content.Context
import com.lifeops.briefing.tags.TagAction
import com.lifeops.briefing.tags.cleanTag
import com.lifeops.briefing.tags.tagEdit
import com.lifeops.briefing.toSync

/** Carries out [action] on the phone's tasks, events and synced settings; true if
 * anything changed, so that the caller can then call localTasksChanged. */
suspend fun applyTag(context: Context, db: LifeOpsDatabase, action: TagAction): Boolean {
    val stored = db.hourSettingDao().getAll().associate { it.key to it.value }
    val edit = tagEdit(action, stored, db.ownedTaskDao().getAll().map { it.toSync() })
    if (edit.tasks.isEmpty() && edit.settings.isEmpty()) return false
    val repository = OwnedTaskRepository(db)
    edit.tasks.forEach { (id, change) -> repository.change(id, change) }
    val stamp = edit.stamp
    if (stamp == null) db.setHourSettings(edit.settings) else db.setHourSettings(edit.settings, stamp)
    when (action) {
        is TagAction.Delete -> EventNotes.retag(context, action.name, null)
        is TagAction.Change -> cleanTag(action.newName)?.let { EventNotes.retag(context, action.name, it) }
        else -> Unit
    }
    // New settings reach the tasks that carry the tag.
    repository.applyLearned()
    return true
}
