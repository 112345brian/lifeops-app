package com.lifeops.desktop

import com.lifeops.briefing.lists.ListAction
import com.lifeops.briefing.lists.listEdit

/** Carries out [action] on the computer's copy of the tasks and synced settings. */
fun TaskStore.applyList(action: ListAction) {
    val edit = listEdit(action, storedHours(), list().tasks)
    edit.tasks.forEach { (id, change) -> update(id, change) }
    edit.delete.forEach { delete(it) }
    if (edit.settings.isNotEmpty()) changeHours(edit.settings, edit.stamp)
}
