package com.lifeops.desktop

import com.lifeops.briefing.scheduling.TimeSpan
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.availability.NotAvailableException
import com.lifeops.briefing.availability.requireCanFinish
import com.lifeops.briefing.durationWords
import com.lifeops.briefing.pins.chainOf
import com.lifeops.briefing.scheduling.Fit
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.label
import com.lifeops.briefing.scheduling.syncFits
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.DefaultPartRules
import com.lifeops.briefing.ui.RoundCheck
import com.lifeops.briefing.ui.ScreenTitle
import com.lifeops.briefing.ui.blockerWords
import com.lifeops.briefing.ui.computed
import com.lifeops.briefing.views.DefaultTaskViews
import com.lifeops.briefing.views.Status
import java.time.Instant
import java.time.ZoneId

/** A goal's steps, which is its chain without itself, as the page lists them. */
internal data class GoalSteps(val ready: List<SyncTask>, val blocked: List<SyncTask>, val done: List<SyncTask>) {
    val total: Int get() = ready.size + blocked.size + done.size
}

/** Each group by due date, undated last. */
internal fun goalSteps(chain: List<SyncTask>, tasks: List<SyncTask>, now: Instant): GoalSteps {
    val by = chain.drop(1).sortedBy { it.deadlineEpochMillis ?: Long.MAX_VALUE }.groupBy { DefaultTaskViews.status(it, tasks, now) }
    return GoalSteps(
        by[Status.READY].orEmpty() + by[Status.DOING].orEmpty(), by[Status.BLOCKED].orEmpty(), by[Status.DONE].orEmpty(),
    )
}

/** The work left in the goal and its steps. */
internal fun chainTimeLeft(chain: List<SyncTask>): Long =
    chain.filterNot { it.completed || it.noOwnWork }.sumOf { it.remainingDurationMillis }

/** One goal: its steps, progress and timeline. */
@Composable
internal fun GoalPage(
    goalId: String, tasks: List<SyncTask>, commands: TaskCommands?, hours: WorkHours, now: Instant,
    busy: List<TimeSpan> = emptyList(), onOpenTask: (String) -> Unit,
) {
    // Another goal starts with nothing scrolled, refused or waiting to be undone.
    key(goalId) { Goal(goalId, tasks, commands, hours, now, onOpenTask, busy) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Goal(
    goalId: String, tasks: List<SyncTask>, commands: TaskCommands?, hours: WorkHours, now: Instant,
    onOpenTask: (String) -> Unit, busy: List<TimeSpan>,
) {
    val zone = ZoneId.systemDefault()
    val today = now.atZone(zone).toLocalDate()
    val chain = remember(goalId, tasks) { chainOf(goalId, tasks) }
    val goal = chain.firstOrNull()
    if (goal == null) {
        Text("Task deleted", Modifier.padding(16.dp))
        return
    }
    val ids = remember(chain) { chain.mapTo(HashSet()) { it.id } }
    val steps = remember(chain, now) { goalSteps(chain, tasks, now) }
    val late = remember(chain) { dueAfterWaiting(chain) }
    val fits by computed(tasks, hours, now, busy, initial = emptyMap<String, Fit>()) { syncFits(tasks, hours, now, zone, busy) }
    val path by computed(goalId, tasks, hours, now, busy, initial = emptyList<String>()) {
        finishPath(goalId, tasks, hours, now, zone, busy)
    }
    val titles = remember(tasks) { tasks.associate { it.id to it.title } }
    val short = ids.filter { fits[it]?.short == true }
    var refused by remember { mutableStateOf<String?>(null) }

    fun tick(step: SyncTask) {
        val save = commands ?: return
        refused = null
        if (!step.completed) {
            try {
                requireCanFinish(step, now.toEpochMilli(), tasks)
            } catch (no: NotAvailableException) {
                refused = "${step.title}: ${no.message}"
                return
            }
        }
        save.setCompleted(step.id, !step.completed)
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("goal-page")) {
        ScreenTitle(goal.title)
        FlowRow(
            Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val middle = Modifier.align(Alignment.CenterVertically)
            if (steps.total > 0) Text("${steps.done.size} of ${steps.total} done", middle)
            val left = chainTimeLeft(chain)
            if (left > 0) Text("${durationWords(left)} left", middle)
            goal.deadlineEpochMillis?.let { Text("Due ${dayLabel(dueDay(it, zone), today)}", middle) }
            if (goal.completed) {
                Text("Done", middle)
            } else {
                fits[goalId]?.let {
                    Text(it.label(goalId, titles::get), middle.testTag("goal-verdict"), fontWeight = FontWeight.Bold,
                        color = if (it.short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onBackground)
                }
            }
            TextButton(onClick = { onOpenTask(goalId) }, middle) { Text("Open task") }
        }
        refused?.let {
            Text(it, Modifier.padding(16.dp, 4.dp), color = MaterialTheme.colorScheme.error)
        }
        for ((name, list) in listOf("Ready" to steps.ready, "Blocked" to steps.blocked, "Done" to steps.done)) {
            if (list.isEmpty()) continue
            Text("$name ${list.size}", Modifier.padding(16.dp, 12.dp, 16.dp, 2.dp).semantics { heading() },
                fontWeight = FontWeight.Black)
            list.forEach { step ->
                key(step.id) {
                    val why = remember(step, tasks) { blockerWords(DefaultPartRules.blockers(step.id, tasks), tasks) }
                    val marked = !step.completed && step.id in path
                    Row(
                        Modifier.fillMaxWidth().clickable(onClickLabel = "Open", role = Role.Button) { onOpenTask(step.id) }
                            .testTag("step-${step.id}").padding(start = 8.dp, end = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(4.dp).height(32.dp)
                            .background(if (marked) MaterialTheme.colorScheme.tertiary else Color.Transparent))
                        RoundCheck(step.completed, MaterialTheme.colorScheme.onSurfaceVariant,
                            "Done: ${step.title}", enabled = commands != null) { tick(step) }
                        Column(Modifier.weight(1f).padding(vertical = 2.dp)) {
                            Text(step.title)
                            why.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                            if (!step.completed) {
                                late[step.id]?.let { Problem("Due after ${titles[it]}") }
                                fits[step.id]?.takeIf { it.short }?.let { Problem(it.label(step.id, titles::get)) }
                            }
                        }
                        if (marked) {
                            Text("Critical path", Modifier.padding(start = 8.dp),
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                        }
                        step.deadlineEpochMillis?.let {
                            Text(dayLabel(dueDay(it, zone), today), Modifier.padding(start = 12.dp),
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        Box(Modifier.padding(top = 16.dp)) {
            TimelinePage(tasks, commands, hours, now, busy, chain = ids, path = path,
                flagged = late.keys + short, onOpenTask = onOpenTask)
        }
    }
}

@Composable
private fun Problem(words: String) {
    Text(words, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
}
