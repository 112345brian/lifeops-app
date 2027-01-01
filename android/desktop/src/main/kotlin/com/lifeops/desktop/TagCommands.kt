package com.lifeops.desktop

import com.lifeops.briefing.tags.TagAction
import com.lifeops.briefing.tags.tagEdit

/** Carries out [action] on the computer's copy of the tasks and synced settings. */
fun TaskStore.applyTag(action: TagAction) {
    val edit = tagEdit(action, storedHours(), list().tasks)
    edit.tasks.forEach { (id, change) -> update(id, change) }
    if (edit.settings.isNotEmpty()) changeHours(edit.settings, edit.stamp)
}
