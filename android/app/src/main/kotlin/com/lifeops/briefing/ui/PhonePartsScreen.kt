package com.lifeops.briefing.ui

import androidx.compose.runtime.Composable
import com.lifeops.briefing.sync.SyncTask

/** False until issue #29 draws the screen; while false nothing leads to it. */
private const val PHONE_PARTS_READY = false

/** The way in from the task list to the tasks that have parts. [tasks] is every task. */
@Composable
internal fun PartsEntry(tasks: List<SyncTask>, onOpenParts: (String) -> Unit) {
    if (!PHONE_PARTS_READY) return
}

/** The parts of the task [taskId]. */
@Composable
internal fun PhonePartsScreen(taskId: String, onOpenTask: (String) -> Unit, onBack: () -> Unit) {
    if (!PHONE_PARTS_READY) return
}
