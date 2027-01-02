package com.lifeops.briefing.ui

import androidx.compose.runtime.Composable
import com.lifeops.briefing.sync.SyncTask

/** False until issue #29 draws the section; while false it takes no room on any form. */
private const val PARTS_SECTION_READY = false

/** What the section can ask of the app it is in. */
interface PartsActions {
    /** Saves a change to any task, the shown one or another. */
    fun change(id: String, edit: (SyncTask) -> SyncTask)

    /** Makes a new task titled [title] as the last part of [wholeId]. */
    fun add(wholeId: String, title: String)

    /** Shows another task. */
    fun open(id: String)
}

/** A task's parts, what it waits for and what it is waiting on, on the task form of both apps.
 * [tasks] is every task. */
@Composable
fun PartsSection(task: SyncTask, tasks: List<SyncTask>, actions: PartsActions) {
    if (!PARTS_SECTION_READY) return
}
