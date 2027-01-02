package com.lifeops.briefing.ui

import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.Item
import com.lifeops.briefing.Estimate
import com.lifeops.briefing.ItemPlan
import com.lifeops.briefing.Plan
import com.lifeops.briefing.STEPS
import com.lifeops.briefing.Source
import com.lifeops.briefing.UNITS
import com.lifeops.briefing.asSteps
import com.lifeops.briefing.asUnits
import com.lifeops.briefing.durationWords
import com.lifeops.briefing.itemLabel
import com.lifeops.briefing.label
import com.lifeops.briefing.namedParts
import com.lifeops.briefing.parseSteps
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.useSuggestion
import com.lifeops.briefing.withItem

private const val SHOWN = 3

/** The task whose "Break down" was just picked, so that its screen opens the steps editor. */
private var breakDownAsked by mutableStateOf<String?>(null)

internal fun askBreakDown(id: String) {
    breakDownAsked = id
}

/** The user's own figure needs no note saying whose it is. */
private fun Estimate.shown(): String = if (source == Source.YOURS && why == null) durationWords(upper) else label()

/** The estimate in use, the steps or items, and how to change them. The same on
 * phone and computer. [change] applies to the task; [finish] records an item;
 * [unbreak] makes it one plain task again. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskBreakdown(
    task: SyncTask, plan: Plan, change: ((SyncTask) -> SyncTask) -> Unit, finish: (String) -> Unit, unbreak: () -> Unit,
    /** Asks Claude for steps, from the steps editor; null where it cannot run. */
    ask: (() -> Unit)? = null,
) {
    var setting by remember(task.id) { mutableStateOf(false) }
    var editing by remember(task.id) { mutableStateOf<ItemPlan?>(null) }
    var all by remember(task.id) { mutableStateOf(false) }
    LaunchedEffect(task.id, breakDownAsked) {
        if (breakDownAsked == task.id) {
            breakDownAsked = null
            setting = !task.completed
        }
    }
    val parts = namedParts(task.spentJson, task.partsJson)
    if (parts.isNotEmpty()) {
        Text("Parts: " + parts.joinToString(", ") { "${it.first} ${durationWords(it.second)}" },
            style = MaterialTheme.typography.bodySmall)
    }
    if (task.completed) {
        if (task.shape != null) UndoBreakdown(task, unbreak)
        return
    }
    Column {
        Text(plan.estimate.shown(), style = MaterialTheme.typography.bodySmall)
        val open = plan.items.filter { !it.done }
        if (plan.items.isNotEmpty()) {
            Text("${plan.items.size - open.size} of ${plan.items.size} done", style = MaterialTheme.typography.bodySmall)
        }
        (if (all) plan.items else open.take(SHOWN)).forEach { row ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val name = itemLabel(task.shape, row.item)
                RoundCheck(row.done, MaterialTheme.colorScheme.outline, "Done: $name") {
                    if (row.done) change { it.withItem(row.item.id, "done" to false) } else finish(row.item.id)
                }
                TextButton(onClick = { editing = row }, modifier = Modifier.weight(1f)) {
                    Text("${itemLabel(task.shape, row.item)}: ${durationWords(row.estimate.upper)}" +
                        if (row.estimate.source == Source.APP || row.estimate.source == Source.YOURS) "" else " (${row.estimate.source.label})")
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val finished = plan.items.size - open.size
            if (plan.items.size > SHOWN || finished > 0) {
                TextButton(onClick = { all = !all }) {
                    Text(when {
                        all -> "Less"
                        finished == 0 -> "All"
                        open.size > SHOWN -> "All, with done"
                        else -> "Show done"
                    })
                }
            }
            IconButton(onClick = { setting = true }) { Icon(FormIcons.Subtasks, contentDescription = "Subtasks") }
            if (task.shape == null && plan.estimate.source != Source.APP) {
                TextButton(onClick = { change(::useSuggestion) }) { Text("Use app estimate") }
            }
            if (task.shape != null) UndoBreakdown(task, unbreak)
        }
    }
    if (setting) BreakdownDialog(task, plan, { setting = false }, change, ask)
    editing?.let { row -> ItemDialog(task, row, { editing = null }, change) }
}

@Composable
private fun UndoBreakdown(task: SyncTask, unbreak: () -> Unit) {
    var asking by remember(task.id) { mutableStateOf(false) }
    TextButton(onClick = { asking = true }) { Text("Undo breakdown") }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("Undo breakdown?") },
            confirmButton = { TextButton(onClick = { asking = false; unbreak() }) { Text("Undo") } },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun BreakdownDialog(
    task: SyncTask, plan: Plan, close: () -> Unit, change: ((SyncTask) -> SyncTask) -> Unit, ask: (() -> Unit)?,
) {
    // Open on the list, ready to type.
    var shape by remember { mutableStateOf<String?>(task.shape ?: STEPS) }
    var count by remember { mutableStateOf(if (task.shape == UNITS) "${plan.items.size}" else "") }
    var steps by remember {
        mutableStateOf(if (task.shape == STEPS) plan.items.joinToString("\n") { it.item.name } else "")
    }
    var sheet by remember { mutableStateOf(task.sheet.orEmpty()) }
    val number = count.trim().toIntOrNull()?.takeIf { it in 1..com.lifeops.briefing.MAX_ITEMS }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Subtasks") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOfNotNull((null to "None").takeIf { task.shape == null }, STEPS to "List", UNITS to "Count").forEach { (value, label) ->
                        FilterChip(selected = shape == value, onClick = { shape = value }, label = { Text(label) })
                    }
                }
                if (shape == UNITS) OutlinedTextField(count, { count = it }, label = { Text("How many") }, singleLine = true)
                if (shape == STEPS) OutlinedTextField(steps, { steps = it }, label = { Text("One per line, minutes optional") })
                OutlinedTextField(sheet, { sheet = it }, label = { Text("Sheet (path or link)") }, singleLine = true)
                ask?.let { TextButton(onClick = { it(); close() }) { Text("Ask Claude") } }
            }
        },
        confirmButton = {
            val ready = when (shape) {
                UNITS -> number != null
                STEPS -> parseSteps(steps).size <= com.lifeops.briefing.MAX_ITEMS
                else -> true
            }
            TextButton(enabled = ready, onClick = {
                val chosen = shape
                val parsed = parseSteps(steps)
                val link = sheet.trim().take(2000).ifEmpty { null }
                change { task ->
                    val shaped = when (chosen) {
                        UNITS -> asUnits(task, number!!)
                        STEPS -> if (parsed.isEmpty()) task else asSteps(task, parsed, byClaude = false)
                        else -> task
                    }
                    shaped.copy(sheet = link)
                }
                close()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

@Composable
private fun ItemDialog(task: SyncTask, row: ItemPlan, close: () -> Unit, change: ((SyncTask) -> SyncTask) -> Unit) {
    val item: Item = row.item
    var minutes by remember { mutableStateOf(if (item.userMillis > 0) "${item.userMillis / 60_000}" else "") }
    val value = minutes.trim().toLongOrNull()?.takeIf { it in 1..100_000 }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(itemLabel(task.shape, item)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(row.estimate.shown(), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(minutes, { minutes = it }, label = { Text("Your minutes") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(enabled = value != null, onClick = {
                change { it.withItem(item.id, "user" to value!! * 60_000) }
                close()
            }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = {
                change { it.withItem(item.id, "user" to 0L, "claude" to 0L, "effort" to 0, "why" to "") }
                close()
            }) { Text("Use suggested time") }
        },
    )
}
