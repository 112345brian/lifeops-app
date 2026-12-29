package com.lifeops.briefing.ui

import com.lifeops.briefing.progressLabel
import com.lifeops.briefing.progressOf
import com.lifeops.briefing.scheduling.Limit
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.Alignment
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.Learning
import com.lifeops.briefing.Pomodoro
import com.lifeops.briefing.availability.waitingWords
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.isAvailable
import com.lifeops.briefing.data.ownedWaiting
import com.lifeops.briefing.durationWords
import com.lifeops.briefing.lastSession
import com.lifeops.briefing.leftLabel
import com.lifeops.briefing.scheduling.Fit
import com.lifeops.briefing.scheduling.isLingering
import com.lifeops.briefing.scheduling.label
import com.lifeops.briefing.shownMinutes
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.toSync
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What can be done with a task from its screen. */
internal interface TaskPanelActions {
    fun setDone(done: Boolean)
    fun start()
    fun stop()
    fun partDone()
    fun fixTime()
    fun log15()
    fun delete()
    /** The next Pomodoro block, after a break. */
    fun nextBlock()
    fun setDependencies(ids: List<String>)
    fun change(edit: (SyncTask) -> SyncTask)
    fun finishItem(item: String)
    fun undoBreakdown()
}

/** Where a task stands and what can be done with it: the verdict, Done, Start and the steps.
 * [extras] is what needs the phone: attachments. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TaskPanel(
    task: OwnedTaskEntity,
    tasks: List<OwnedTaskEntity>,
    now: Instant,
    fit: Fit?,
    /** When its running timer started. */
    started: Long?,
    block: Pomodoro.Block?,
    busy: Boolean,
    actions: TaskPanelActions,
    limit: Limit? = null,
    onLimit: (Limit) -> Unit = {},
    /** Asks Claude for the total; null where nothing can. */
    spark: (() -> Unit)? = null,
    /** Ways to fix a task that does not fit, under its verdict. */
    waysOut: @Composable () -> Unit = {},
    extras: @Composable () -> Unit = {},
) {
    val zone = ZoneId.systemDefault()
    val stamp = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a")
    fun at(millis: Long) = stamp.format(Instant.ofEpochMilli(millis).atZone(zone))
    val synced = remember(tasks) { tasks.map { it.toSync() } }
    val learning = remember(synced) { Learning(synced) }
    val shared = task.toSync()
    val waiting = ownedWaiting(tasks)
    val done = task.completed
    // Not yet available, or waiting for another task: it can be changed but not worked on.
    val later = !done && !task.isAvailable(now.toEpochMilli(), waiting)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        fit?.let {
            Text(it.label(task.id) { id -> tasks.find { t -> t.id == id }?.title }, style = MaterialTheme.typography.titleMedium,
                color = if (it.short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        }
        limit?.let { LimitLine(it, onLimit) }
        waysOut()
        task.deadlineEpochMillis?.let {
            Text("Due ${at(it)}", style = MaterialTheme.typography.bodyMedium,
                color = if (!done && it < now.toEpochMilli()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (done) "Done" else leftLabel(task.estimatedDurationMillis, task.spentDurationMillis, task.remainingDurationMillis),
                style = MaterialTheme.typography.bodyMedium)
            spark?.let { AskTotal(it) }
        }
        if (isLingering(task.deadlineEpochMillis, task.earliestStartEpochMillis, done, now.toEpochMilli())) {
            Text("Lingering", style = MaterialTheme.typography.bodySmall)
        }
        progressOf(task.toSync()).let { (worked, total) ->
            if (shownMinutes(worked) > 0) Text(progressLabel(worked, total), style = MaterialTheme.typography.bodySmall)
        }
        block?.takeIf { it.task == task.id }?.let {
            val until = DateTimeFormatter.ofPattern("h:mm a").format(Instant.ofEpochMilli(it.endsAt).atZone(zone))
            val over = !it.working && now.toEpochMilli() >= it.endsAt
            Text(if (over) "Break over" else "${if (it.working) "Break at" else "Break until"} $until",
                style = MaterialTheme.typography.bodySmall)
            if (!it.working) {
                TextButton(enabled = !busy, onClick = actions::nextBlock) { Text(if (over) "Start" else "Start now") }
            }
        }
        started?.let { Text("Timing since ${at(it)}", style = MaterialTheme.typography.bodySmall) }
        if (later) {
            if (task.earliestStartEpochMillis > now.toEpochMilli()) {
                Text("Opens ${at(task.earliestStartEpochMillis)}", style = MaterialTheme.typography.bodySmall)
            }
            waiting[task.id]?.let { ids ->
                Text(waitingWords(ids) { id -> tasks.find { it.id == id }?.title }, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (!later) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy, onClick = { actions.setDone(!done) }) { Text(if (done) "Undo done" else "Done") }
            if (started != null) {
                OutlinedButton(enabled = !busy, onClick = actions::stop) { Text("Stop") }
                OutlinedButton(enabled = !busy, onClick = actions::partDone) { Text("Part done") }
            } else if (!done) {
                OutlinedButton(enabled = !busy, onClick = actions::start) { Text("Start") }
            }
        }
        task.notes?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        task.location?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        TaskBreakdown(shared, learning.plan(shared), change = actions::change, finish = actions::finishItem,
            unbreak = actions::undoBreakdown)
        // Files and notes can be added before the task can be started.
        if (!done) extras()
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!later) {
                if (!done) TextButton(enabled = !busy, onClick = actions::log15) { Text("Log 15 min") }
                if (started == null && lastSession(task.spentJson) != null) {
                    TextButton(enabled = !busy, onClick = actions::fixTime) { Text("Fix time") }
                }
            }
            if (!done) WaitsFor(shared, synced, actions::setDependencies)
            TextButton(enabled = !busy, onClick = actions::delete) { Text("Delete") }
        }
    }
}
