package com.lifeops.briefing.ui

import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lifeops.briefing.scheduling.Fit
import com.lifeops.briefing.scheduling.Limit
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.dropOutcome
import com.lifeops.briefing.scheduling.dueOn
import com.lifeops.briefing.scheduling.firstFit
import com.lifeops.briefing.scheduling.hoursOutcome
import com.lifeops.briefing.scheduling.isLingering
import com.lifeops.briefing.scheduling.isOverdue
import com.lifeops.briefing.scheduling.label
import com.lifeops.briefing.scheduling.laterOutcome
import com.lifeops.briefing.scheduling.missedTasks
import com.lifeops.briefing.scheduling.overBy
import com.lifeops.briefing.scheduling.sweepTasks
import com.lifeops.briefing.scheduling.syncDayLoads
import com.lifeops.briefing.scheduling.weekLine
import com.lifeops.briefing.scheduling.words
import com.lifeops.briefing.sync.SyncTask
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** What the answers are worked out from: the same things the list's verdicts are. */
class Planned(
    val tasks: List<SyncTask>,
    val hours: WorkHours,
    val now: Instant,
    val zone: ZoneId,
    val busy: List<TimeSpan>,
)

/** A way out of a short task that shows its result before it saves. */
sealed interface Way {
    val id: String
    data class Later(override val id: String) : Way
    data class More(override val id: String, val limit: Limit) : Way
    data class Delete(override val id: String) : Way
}

/** The four ways out of a short task, as the task's own screen shows them. An overdue one has no hours to add to. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WaysOutButtons(id: String, limit: Limit?, onWay: (Way) -> Unit, onBreakDown: () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = { onWay(Way.Later(id)) }) { Text("Later date") }
        limit?.let { TextButton(onClick = { onWay(Way.More(id, it)) }) { Text("More hours") } }
        TextButton(onClick = { askBreakDown(id); onBreakDown() }) { Text("Break down") }
        TextButton(onClick = { onWay(Way.Delete(id)) }) { Text("Delete") }
    }
}

/** A row's one control for the ways out of trouble; [choices] are what it opens. */
@Composable
fun FixButton(title: String, choices: List<Pair<String, () -> Unit>>, note: String? = null) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, Modifier.semantics { contentDescription = "Fix: $title" }) { Text("Fix") }
        DropdownMenu(open, { open = false }) {
            // The row cuts a long status short; here it is whole.
            note?.let {
                Text(it, Modifier.widthIn(max = 260.dp).padding(horizontal = 12.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            choices.forEach { (label, act) -> DropdownMenuItem(text = { Text(label) }, onClick = { open = false; act() }) }
        }
    }
}

/** What a task row's [FixButton] offers, or null where there is nothing to fix. */
@Composable
fun rowFix(
    task: SyncTask, fit: Fit?, limit: Limit?, status: String?,
    onWay: (Way) -> Unit, onBreakDown: () -> Unit, onOpenLimit: (Limit) -> Unit,
): (@Composable () -> Unit)? {
    if (task.completed) return null
    val choices: List<Pair<String, () -> Unit>> = if (fit?.short == true) listOfNotNull(
        "Later date" to { onWay(Way.Later(task.id)) },
        limit?.let { "More hours" to { onWay(Way.More(task.id, it)) } },
        "Break down" to { askBreakDown(task.id); onBreakDown() },
        "Delete" to { onWay(Way.Delete(task.id)) },
    ) else listOfNotNull(limit?.let { it.words to { onOpenLimit(it) } })
    if (choices.isEmpty()) return null
    return { FixButton(task.title, choices, status) }
}

/**
 * Deleting with a way back: the task is [hidden] while Undo is offered on [host],
 * and deleted when the offer ends, however it ends (leaving the screen too).
 */
class DeleteOffer(
    val host: SnackbarHostState,
    private val scope: CoroutineScope,
    /** Several in one go, where that saves once. */
    private val deleteAll: (suspend (List<String>) -> Unit)? = null,
    /** Asks before anything is hidden; [go] is what then happens. Open parts are asked about here. */
    private val ask: (ids: List<String>, go: () -> Unit) -> Unit = { _, go -> go() },
    private val delete: suspend (String) -> Unit,
) {
    var hidden by mutableStateOf(emptySet<String>())
        private set

    fun offer(id: String, message: String) = offerAll(listOf(id), message)

    /** One offer, and one Undo, for all of [ids]. */
    fun offerAll(ids: List<String>, message: String) {
        val wanted = ids.filter { it !in hidden }
        if (wanted.isEmpty()) return
        ask(wanted) { take(wanted, message) }
    }

    private fun take(ids: List<String>, message: String) {
        val gone = ids.filter { it !in hidden }
        if (gone.isEmpty()) return
        hidden = hidden + gone
        // Started at once, so that leaving straight away still reaches the delete.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var undone = false
            try {
                host.currentSnackbarData?.dismiss()
                undone = host.showSnackbar(message, "Undo", duration = SnackbarDuration.Long) ==
                    SnackbarResult.ActionPerformed
            } finally {
                try {
                    if (!undone) withContext(NonCancellable) {
                        if (gone.size > 1 && deleteAll != null) deleteAll.invoke(gone) else gone.forEach { delete(it) }
                    }
                } finally {
                    hidden = hidden - gone.toSet()
                }
            }
        }
    }
}

fun deletedWords(task: SyncTask): String =
    "Deleted: ${task.title}" + if (task.recurrenceJson != null) ". Stops repeating" else ""

fun deletedWords(tasks: List<SyncTask>): String =
    tasks.singleOrNull()?.let(::deletedWords) ?: "Deleted ${tasks.size} tasks"

/** The one dialog behind [way]. Nothing is saved until its button is pressed. */
@Composable
fun WayDialog(
    way: Way, planned: Planned, onClose: () -> Unit,
    onDeadline: (id: String, deadline: Long) -> Unit, onOpenLimit: (Limit) -> Unit,
) {
    val task = planned.tasks.find { it.id == way.id } ?: return
    when (way) {
        is Way.Later -> LaterDialog(task, planned, onClose) { onDeadline(task.id, it); onClose() }
        is Way.More -> {
            val result by computed(way, planned.tasks, planned.hours, initial = "…") {
                hoursOutcome(way.limit, planned.tasks, task.id, planned.hours, planned.now, planned.zone, planned.busy)
            }
            AlertDialog(
                onDismissRequest = onClose,
                title = { Text(way.limit.words) },
                text = { Text(result) },
                confirmButton = { TextButton(onClick = { onOpenLimit(way.limit); onClose() }) { Text("Open") } },
                dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
            )
        }
        // Deleting is offered back instead of asked about; see DeleteOffer.
        is Way.Delete -> Unit
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LaterDialog(task: SyncTask, planned: Planned, onClose: () -> Unit, onSave: (Long) -> Unit) {
    var picked by remember(task.id) { mutableStateOf<LocalDate?>(null) }
    var picking by remember { mutableStateOf(false) }
    // Wrapped: "not worked out yet" and "no date fits" are told apart.
    val first by computed(task.id, planned.tasks, planned.hours, initial = null) {
        listOf(firstFit(planned.tasks, task.id, planned.hours, planned.now, planned.zone, planned.busy))
    }
    val date = picked ?: first?.single()
    val deadline = date?.let { dueOn(task, it, planned.zone) }?.takeIf { it > planned.now.toEpochMilli() }
    val result by computed(deadline, planned.tasks, planned.hours, initial = "") {
        deadline?.let {
            laterOutcome(planned.tasks, task.id, it, planned.hours, planned.now, planned.zone, planned.busy)
        }.orEmpty()
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(task.title) },
        text = {
            Column {
                TextButton(onClick = { picking = true }) {
                    Text(date?.format(DateTimeFormatter.ofPattern("EEE MMM d")) ?: "Pick date")
                }
                Text(if (date == null && first != null) "No date fits" else result)
            }
        },
        confirmButton = { TextButton(enabled = deadline != null, onClick = { onSave(deadline!!) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
    if (picking) {
        // The picker works in UTC midnights, so convert both ways in UTC.
        val state = rememberDatePickerState(
            (date ?: planned.now.atZone(planned.zone).toLocalDate()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { picked = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                    picking = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
}

/**
 * Everything the list warns about, in one place and two lines: the missed task
 * asked about (the newest first; unanswered, it goes after a week), and whether
 * there is time for the rest. A tap shows the coming week, a row a day.
 */
@Composable
fun RiskBanner(
    planned: Planned, verdicts: Map<String, Fit>, note: String?,
    onWay: (Way) -> Unit, onDone: (id: String) -> Unit,
    /** The tasks with a row under this card: a missed one of them is shown there, not here too. */
    listed: Set<String> = emptySet(),
) {
    var open by remember { mutableStateOf(false) }
    val minute = planned.now.epochSecond / 60
    val days by computed(planned.tasks, planned.hours, planned.busy, minute, initial = emptyList()) {
        syncDayLoads(planned.tasks, planned.hours, planned.now, planned.zone, planned.busy)
    }
    val missed = missedTasks(planned.tasks, planned.now).filter { it.id !in listed }
    val task = missed.firstOrNull()
    val week = days.takeIf { planned.tasks.any { !it.completed } }.orEmpty()
    val counted = verdicts.values.filterNot { it.released }
    val short = counted.count { it.short }
    val fits = when {
        verdicts.isEmpty() -> null
        short == 0 -> "Everything with a deadline fits."
        else -> "Not enough time for $short of ${counted.size}."
    }
    if (task == null && fits == null && week.isEmpty()) return
    val over = overBy(week)
    val end = week.lastOrNull()?.date?.plusDays(1)?.atStartOfDay(planned.zone)?.toInstant()?.toEpochMilli() ?: 0
    // Hours of its own can make one short where the week as a whole has room.
    val weekShort = over.any { it } ||
        planned.tasks.any { verdicts[it.id]?.let { fit -> fit.short && !fit.overdue } == true && (it.deadlineEpochMillis ?: Long.MAX_VALUE) <= end }
    val bad = task != null || short > 0 || weekShort
    val error = MaterialTheme.colorScheme.error
    val plain = MaterialTheme.colorScheme.onSurface
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val line = week.takeIf { it.isNotEmpty() }?.let(::weekLine)
    val head = task?.let { "Missed: ${it.title}" + if (missed.size > 1) " (+${missed.size - 1})" else "" } ?: fits ?: line.orEmpty()
    // Totals with room to spare would seem to deny "not enough time": they wait for the tap.
    val denies = short > 0 && over.none { it }
    val under = listOfNotNull(fits.takeIf { task != null }, line.takeIf { it != head && (open || !denies) }, note)
    Surface(
        Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(6.dp),
    ) {
        Column(Modifier.clickable(onClickLabel = "Show the week") { open = !open }) {
            Row(Modifier.heightIn(min = 48.dp).padding(start = if (task == null) 12.dp else 0.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                task?.let { RoundCheck(false, MaterialTheme.colorScheme.outline, "Done: ${it.title}") { onDone(it.id) } }
                Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    Text(head, style = MaterialTheme.typography.titleSmall, color = if (bad) error else plain,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (under.isNotEmpty()) Text(under.joinToString(" \u00b7 "), style = MaterialTheme.typography.bodySmall,
                        color = quiet, maxLines = if (open) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
                }
                task?.let {
                    FixButton(it.title, listOf(
                        "New date" to { onWay(Way.Later(it.id)) },
                        "Delete" to { onWay(Way.Delete(it.id)) },
                    ))
                }
            }
            if (open) week.zip(over).forEach { (day, tooMuch) ->
                Text(
                    "${day.date.format(DateTimeFormatter.ofPattern("EEE d"))} \u00b7 ${day.due.words()} due \u00b7 ${day.free.words()} free",
                    Modifier.padding(horizontal = 12.dp),
                    style = MaterialTheme.typography.bodyMedium, color = if (tooMuch) error else plain,
                )
            }
        }
    }
}

/** The weekly look at what is overdue, short or lingering: a new date, delete it, or keep it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SweepScreen(
    planned: Planned, verdicts: Map<String, Fit>, onWay: (Way) -> Unit, onClose: () -> Unit,
    /** Where Undo is offered: this window covers the screen's own. */
    host: SnackbarHostState,
) {
    var kept by remember { mutableStateOf(emptySet<String>()) }
    val left = sweepTasks(planned.tasks, verdicts, planned.now, planned.hours.sets.prefer).filter { it.id !in kept }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
            Column(Modifier.padding(16.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Sweep", style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onClose) { Text("Close") }
                }
                if (left.isEmpty()) Text("Nothing left")
                LazyColumn(Modifier.weight(1f)) {
                    items(left, key = { it.id }) { task ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                            Text(task.title, style = MaterialTheme.typography.bodyLarge)
                            val why = when {
                                isOverdue(task, planned.now) -> "Overdue"
                                isLingering(task, planned.now) -> "Lingering"
                                else -> verdicts[task.id]
                                    ?.label(task.id) { id -> planned.tasks.find { it.id == id }?.title }.orEmpty()
                            }
                            Text(why, style = MaterialTheme.typography.bodySmall,
                                color = if (why == "Lingering") MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.error)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { onWay(Way.Later(task.id)) }) { Text("New date") }
                                TextButton(onClick = { onWay(Way.Delete(task.id)) }) { Text("Delete") }
                                TextButton(onClick = { kept = kept + task.id }) { Text("Keep") }
                            }
                            HorizontalDivider()
                        }
                    }
                }
                SnackbarHost(host)
            }
        }
    }
}
