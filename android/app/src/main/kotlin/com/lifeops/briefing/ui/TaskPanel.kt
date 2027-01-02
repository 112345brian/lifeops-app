package com.lifeops.briefing.ui

import com.lifeops.briefing.tasks.repeatsWaitFor
import com.lifeops.briefing.ui.FreshCard
import com.lifeops.briefing.tasks.completedFor
import com.lifeops.briefing.ui.ProgressCard
import com.lifeops.briefing.scheduling.Limit
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.Learning
import com.lifeops.briefing.Pomodoro
import com.lifeops.briefing.availability.waitingWords
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.isAvailable
import com.lifeops.briefing.data.ownedWaiting
import com.lifeops.briefing.lastSession
import com.lifeops.briefing.rememberPlanningHours
import com.lifeops.briefing.scheduling.taskPace
import com.lifeops.briefing.scheduling.Fit
import com.lifeops.briefing.scheduling.isLingering
import com.lifeops.briefing.scheduling.label
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.toSync
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What can be done with a task from its screen. */
internal interface TaskPanelActions {
    fun start()
    fun stop()
    fun partDone()
    /** The next Pomodoro block, after a break. */
    fun nextBlock()
    fun change(edit: (SyncTask) -> SyncTask)
    /** [change] on another task, such as the whole this is a part of. */
    fun changeOther(id: String, edit: (SyncTask) -> SyncTask)
    /** [change], then mark it done. */
    fun finish(edit: (SyncTask) -> SyncTask)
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
    /** Ways to fix a task that does not fit, under its verdict. */
    waysOut: @Composable () -> Unit = {},
    /** Null where the parts of a task cannot be changed. */
    parts: PartsActions? = null,
    /** Asks Claude for steps; null where it cannot run. */
    askSteps: (() -> Unit)? = null,
    /** False where the form shows [TaskProgress] itself. */
    showProgress: Boolean = true,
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
        if (repeatsWaitFor(task.id, synced)) FreshCard(task.freshEachRepeat) { fresh ->
            actions.change { it.copy(freshEachRepeat = fresh) }
        }
        if (!done) TaskCalendarCard(task.syncCalendar) { choice -> actions.change { it.copy(syncCalendar = choice) } }
        if (done) Text("Done", style = MaterialTheme.typography.bodySmall)
        else if (showProgress) TaskProgress(task, tasks, now, actions)
        if (isLingering(task.deadlineEpochMillis, task.earliestStartEpochMillis, done, now.toEpochMilli())) {
            Text("Lingering", style = MaterialTheme.typography.bodySmall)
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
        // Timing starts from the menu; while it runs, this is where it ends.
        if (!later && started != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !busy, onClick = actions::stop) { Text("Stop") }
            OutlinedButton(enabled = !busy, onClick = actions::partDone) { Text("Part done") }
        }
        // A finished task reminds of nothing.
        if (!done) key(task.id) {
            ReminderCard(task.remindersJson, task.deadlineEpochMillis != null, now, !busy, zone) { edit ->
                actions.change { it.copy(remindersJson = edit(it.remindersJson)) }
            }
        }
        parts?.let { PartsSection(shared, synced, it) }
        TaskBreakdown(shared, learning.plan(shared), change = actions::change, finish = actions::finishItem,
            unbreak = actions::undoBreakdown, ask = askSteps)
        AssessmentNote(shared, synced, actions::changeOther)
        // Files and notes can be added before the task can be started.
        if (!done) extras()
    }
}

/** The timing entries of a saved task's menu. */
internal fun timingMenu(task: OwnedTaskEntity, later: Boolean, started: Long?, actions: TaskPanelActions): List<Pair<String, () -> Unit>> =
    if (later || task.completed) emptyList() else listOfNotNull(
        ("Start timer" to actions::start).takeIf { started == null },
    )

/** What of an unfinished task is done; filling it finishes the task. */
@Composable
internal fun TaskProgress(task: OwnedTaskEntity, tasks: List<OwnedTaskEntity>, now: Instant, actions: TaskPanelActions) {
    // With no work of its own there is no total to measure against.
    if (task.completed || task.noOwnWork && task.spentDurationMillis <= 0) return
    // One that still waits for something cannot be finished: only its time is kept.
    val later = !task.isAvailable(now.toEpochMilli(), ownedWaiting(tasks))
    val pace = taskPace(task.toSync(), rememberPlanningHours(), now.atZone(ZoneId.systemDefault()).toLocalDate(), tasks = tasks.map { it.toSync() })
    ProgressCard(task.spentDurationMillis, task.estimatedDurationMillis, pace) { millis, full ->
        val edit = { it: SyncTask -> it.completedFor(millis, System.currentTimeMillis()) }
        if (full && !later) actions.finish(edit) else actions.change(edit)
    }
}
