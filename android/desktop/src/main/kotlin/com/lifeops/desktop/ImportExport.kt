package com.lifeops.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.io.ImportBundle
import com.lifeops.briefing.io.ImportPlan
import com.lifeops.briefing.io.copyWithParts
import com.lifeops.briefing.io.exportCsv
import com.lifeops.briefing.io.exportJson
import com.lifeops.briefing.io.parseImport
import com.lifeops.briefing.io.parseLines
import com.lifeops.briefing.io.planImport
import com.lifeops.briefing.io.previewLines
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.writeAtomically
import com.lifeops.briefing.tags.PRIORITY_PICKED
import com.lifeops.briefing.tasks.partIds
import com.lifeops.briefing.tasks.withPart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

private const val MAX_FILE_BYTES = 20L * 1024 * 1024
private const val PREVIEW_LINES = 100
private const val CHOICES = 8

private fun newTaskId() = "local:${UUID.randomUUID()}"

/** What importing [bundle] into [store] would do. */
internal fun TaskStore.plan(bundle: ImportBundle, into: String? = null, now: Long = System.currentTimeMillis()): ImportPlan {
    val list = list()
    val here = list.tasks.mapTo(mutableSetOf()) { it.id }
    val deleted = bundle.tasks.map { it.id }.filter { it !in here && wasDeleted(it) }.toSet()
    return planImport(bundle, list.tasks, now, deleted, list.hourSets.bufferMinutes, into)
}

/** Saves what [plan] adds, then the parts it gives to tasks already here. */
internal fun TaskStore.carryOut(plan: ImportPlan) {
    val before = list().tasks
    val there = before.mapTo(mutableSetOf()) { it.id }
    plan.add.filter { it.id !in there }.forEach { saveNew(it) }
    // Added to the tasks as they are now, so that only the new links are written.
    val planned = plan.here.associateBy { it.id }
    val linked = before.map { task ->
        val wanted = planned[task.id] ?: return@map task
        val gained = wanted.partIds - task.partIds.toSet()
        if (gained.isEmpty()) task else gained.fold(task) { whole, part -> whole.withPart(part) }
    }
    writeLinks(this, before, linked)
}

/** [task] as it is, under its own id. The store makes a task only from some of its fields, so it
 * is made and then replaced. */
internal fun TaskStore.saveNew(task: SyncTask) {
    add(
        task.title, 1, priority = task.priority.coerceIn(-1, 2), kind = task.kind.orEmpty(),
        extras = TaskExtras(priorityPicked = task.prioritySource == PRIORITY_PICKED), id = task.id, notes = task.notes,
    )
    update(task.id) { made ->
        task.copy(createdAtEpochMillis = task.createdAtEpochMillis ?: made.createdAtEpochMillis)
    }
}

/** Blocks until the dialog closes; null when it was cancelled. */
private fun chooseFile(title: String, mode: Int, name: String? = null): File? {
    val dialog = FileDialog(null as Frame?, title, mode)
    if (name != null) dialog.file = name
    dialog.isVisible = true
    return dialog.files.firstOrNull()
}

private fun readImport(file: File): ImportBundle {
    require(file.length() <= MAX_FILE_BYTES) { "The file is over 20 MB" }
    return parseImport(file.name, file.readText())
}

@Composable
private fun Heading(text: String) {
    Spacer(Modifier.height(20.dp))
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(8.dp))
}

private class Pending(val bundle: ImportBundle, val into: String?, val plan: ImportPlan)

/** Settings, Import and export. */
@Composable
internal fun ImportExportPane(tasks: List<SyncTask>, store: TaskStore = remember { TaskStore() }) {
    val scope = rememberCoroutineScope()
    var all by remember { mutableStateOf(tasks) }
    var pending by remember { mutableStateOf<Pending?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var lines by remember { mutableStateOf("") }
    var wholeSearch by remember { mutableStateOf("") }
    var whole by remember { mutableStateOf<SyncTask?>(null) }
    var templateSearch by remember { mutableStateOf("") }
    LaunchedEffect(tasks) { all = tasks }

    /** Runs [work] off the window, one at a time, and says what went wrong. */
    fun run(work: () -> String?, after: () -> Unit = {}) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try {
                message = withContext(Dispatchers.IO) { work() }
                after()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: "That did not work"
            }
            try {
                all = withContext(Dispatchers.IO) { store.list().tasks }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = message ?: "Could not read tasks"
            }
            busy = false
        }
    }

    fun preview(read: () -> ImportBundle, into: String? = null) {
        var found: Pending? = null
        pending = null
        run({
            val bundle = read()
            found = Pending(bundle, into, store.plan(bundle, into))
            null
        }) { pending = found }
    }

    Column {
        message?.let { Text(it, Modifier.padding(vertical = 8.dp)) }
        if (busy) Text("Working…", color = MaterialTheme.colorScheme.onSurfaceVariant)

        pending?.let { waiting ->
            val plan = waiting.plan
            Heading(plan.format)
            Text(
                listOfNotNull(
                    "${plan.add.size} to add",
                    "${plan.already} already here".takeIf { plan.already > 0 },
                    "${plan.deleted} deleted before, left out".takeIf { plan.deleted > 0 },
                ).joinToString(" · "),
                fontWeight = FontWeight.Bold,
            )
            plan.warnings.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            val shown = remember(plan) { previewLines(plan) }
            shown.take(PREVIEW_LINES).forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
            if (shown.size > PREVIEW_LINES) Text("and ${shown.size - PREVIEW_LINES} more")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // With nothing new there may still be pasted tasks to link.
                Button(enabled = !busy && (plan.add.isNotEmpty() || waiting.into != null), onClick = {
                    run({
                        // Planned again, for what changed while the preview was open.
                        val now = store.plan(waiting.bundle, waiting.into)
                        store.carryOut(now)
                        "Added ${now.add.size}"
                    }) {
                        pending = null
                        if (waiting.into != null || waiting.bundle.format == "Pasted lines") lines = ""
                    }
                }) { Text("Import") }
                TextButton(enabled = !busy, onClick = { pending = null }) { Text("Cancel") }
            }
        }

        Heading("Import")
        Text("Trello JSON, GitHub issues JSON or Projects TSV, CSV, or a LifeOps export.")
        Button(enabled = !busy, onClick = {
            chooseFile("Import", FileDialog.LOAD)?.let { file -> preview({ readImport(file) }) }
        }) { Text("Choose file") }

        Heading("Paste lines")
        OutlinedTextField(
            lines, { lines = it }, label = { Text("One task a line; indent for parts") },
            minLines = 4, maxLines = 12, modifier = Modifier.fillMaxWidth(),
        )
        val chosen = whole
        if (chosen == null) {
            OutlinedTextField(
                wholeSearch, { wholeSearch = it }, label = { Text("Part of (optional)") }, singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (wholeSearch.isNotBlank()) {
                all.filter { !it.completed && it.title.contains(wholeSearch.trim(), true) }.take(CHOICES).forEach {
                    TextButton(onClick = { whole = it; wholeSearch = "" }) { Text(it.title) }
                }
            }
        } else {
            FilterChip(selected = true, onClick = { whole = null }, label = { Text("Part of ${chosen.title} ✕") })
        }
        Button(enabled = !busy && lines.isNotBlank(), onClick = {
            val text = lines
            preview({
                parseLines(text, ::newTaskId).also { require(it.tasks.isNotEmpty()) { "No lines to add" } }
            }, whole?.id)
        }) { Text("Preview") }

        Heading("Export")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("JSON" to "lifeops-tasks.json", "CSV" to "lifeops-tasks.csv").forEach { (kind, name) ->
                OutlinedButton(enabled = !busy, onClick = {
                    chooseFile("Export", FileDialog.SAVE, name)?.let { file ->
                        run({
                            val now = store.list().tasks
                            writeAtomically(file.absoluteFile, if (kind == "JSON") exportJson(now) else exportCsv(now))
                            "Exported ${now.size} tasks to ${file.name}"
                        })
                    }
                }) { Text("Export $kind") }
            }
        }
        Text("JSON keeps everything; CSV opens in a spreadsheet.", style = MaterialTheme.typography.bodySmall)

        Heading("Templates")
        Text("Copy a task and its parts as new work.")
        OutlinedTextField(
            templateSearch, { templateSearch = it }, label = { Text("Find") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        all.filter { it.partIds.isNotEmpty() && it.title.contains(templateSearch.trim(), true) }.take(CHOICES).forEach {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(it.title, Modifier.weight(1f))
                TextButton(enabled = !busy, onClick = {
                    run({
                        val copies = copyWithParts(it.id, store.list().tasks, ::newTaskId)
                        copies.forEach { copy -> store.saveNew(copy) }
                        "Copied ${it.title}: ${copies.size} tasks"
                    })
                }) { Text("Copy") }
            }
        }
    }
}
