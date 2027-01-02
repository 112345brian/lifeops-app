package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.availability.reaches
import com.lifeops.briefing.availability.waitingWords
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.Blocker
import com.lifeops.briefing.tasks.DefaultPartRules
import com.lifeops.briefing.tasks.LinkResult
import com.lifeops.briefing.tasks.parseDueAt
import com.lifeops.briefing.tasks.partIds
import com.lifeops.briefing.tasks.withPart
import com.lifeops.briefing.tasks.withoutPart
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** False would take the section off every form. */
private const val PARTS_SECTION_READY = true

/** What the section can ask of the app it is in. */
interface PartsActions {
    /** Saves a change to any task, the shown one or another. */
    fun change(id: String, edit: (SyncTask) -> SyncTask)

    /** Makes a new task titled [title] as the last part of [wholeId]. */
    fun add(wholeId: String, title: String)

    /** Shows another task. */
    fun open(id: String)
}

/** How many existing tasks are offered before the search has to narrow them. */
private const val OFFERED = 5

private const val MAX_WAITING_TEXT = 200

private val CHECK_DAY = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.US)

/** [this] waiting on [text] and asked about again at [checkAgain]; blank text is nothing, and
 * then there is nothing to ask about. */
internal fun SyncTask.waitingOnText(text: String, checkAgain: Long?): SyncTask {
    val clean = text.replace("\u0000", "").trim().take(MAX_WAITING_TEXT).ifEmpty { null }
    return copy(waitingOn = clean, checkAgainEpochMillis = checkAgain.takeIf { clean != null })
}

/** What [blockers] say, one line for each reason. [tasks] gives the names. */
fun blockerWords(blockers: List<Blocker>, tasks: List<SyncTask>): List<String> {
    val titles = tasks.associate { it.id to it.title }
    val open = blockers.count { it is Blocker.OpenPart }
    val waits = blockers.filterIsInstance<Blocker.WaitsFor>().map { it.id }
    return listOfNotNull(
        when (open) {
            0 -> null
            1 -> "1 part open"
            else -> "$open parts open"
        },
        waits.takeIf { it.isNotEmpty() }?.let { waitingWords(it) { id -> titles[id] } },
    ) + blockers.filterIsInstance<Blocker.EarlierPart>().map { "After ${titles[it.id] ?: it.id}" }.distinct() +
        blockers.filterIsInstance<Blocker.WaitingOn>().map { "Waiting on ${it.text}" }
}

/** Open tasks whose title holds [query] and that are not yet a part of [whole]. Whether one
 * would make a loop is asked only when it is picked. */
internal fun partCandidates(whole: SyncTask, tasks: List<SyncTask>, query: String): List<SyncTask> {
    val words = query.replace("\u0000", "").trim()
    if (words.isEmpty()) return emptyList()
    val had = whole.partIds.toSet()
    return tasks.filter {
        !it.completed && it.id != whole.id && it.id !in had && it.title.contains(words, ignoreCase = true)
    }
}

/** Why the parts of [whole] cannot be put in order, or null when they can: an open part that
 * already waits for a later one would then make a loop. */
internal fun inOrderRefusal(whole: String, tasks: List<SyncTask>): String? {
    val open = tasks.filterNot { it.completed }
    val links = open.associate { it.id to dependencyIds(it.dependenciesJson) + it.partIds }
    val parts = DefaultPartRules.parts(whole, open).map { it.id }
    for (i in parts.indices) for (j in i + 1 until parts.size) {
        val later = listOf(parts[j]) + DefaultPartRules.allParts(parts[j], open).map { it.id }
        if (later.any { it != parts[i] && reaches(parts[i], it, links) }) return "That would make a loop"
    }
    return null
}

/** A task's parts, what it waits for and what it is waiting on, on the task form of both apps.
 * [tasks] is every task. What it waits for is picked in the form's own "Waits for" field. */
@Composable
fun PartsSection(task: SyncTask, tasks: List<SyncTask>, actions: PartsActions) {
    if (!PARTS_SECTION_READY) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        PartList(task, tasks, actions)
        val blockers = remember(task.id, tasks) { DefaultPartRules.blockers(task.id, tasks) }
        // The parts are listed above and what is waited on has its own field below.
        blockers.filterIsInstance<Blocker.WaitsFor>().forEach { wait ->
            TextButton(onClick = { actions.open(wait.id) }) {
                Text("Waits for ${tasks.find { it.id == wait.id }?.title ?: wait.id}")
            }
        }
        blockerWords(blockers.filterIsInstance<Blocker.EarlierPart>(), tasks).forEach {
            Text(it, style = MaterialTheme.typography.bodySmall)
        }
        if (!task.completed) WaitingOnField(task, actions)
    }
}

@Composable
private fun PartList(task: SyncTask, tasks: List<SyncTask>, actions: PartsActions) {
    val parts = remember(task.id, tasks) { DefaultPartRules.parts(task.id, tasks) }
    var title by remember(task.id) { mutableStateOf("") }
    var refused by remember(task.id) { mutableStateOf<String?>(null) }

    fun addNew() {
        val clean = title.replace("\u0000", "").trim()
        if (clean.isEmpty()) return
        actions.add(task.id, clean)
        title = ""
        refused = null
    }

    fun addExisting(id: String) {
        when (val result = DefaultPartRules.addPart(task.id, id, tasks)) {
            is LinkResult.Refused -> refused = result.why
            is LinkResult.Done -> {
                // Added to the task as it is when saved, so that nothing else is undone.
                if (result.changed.isNotEmpty()) actions.change(task.id) { it.withPart(id) }
                title = ""
                refused = null
            }
        }
    }

    Text("Parts" + if (parts.isEmpty()) "" else " (${parts.count { it.completed }} of ${parts.size} done)")
    parts.forEach { part ->
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { actions.open(part.id) }, modifier = Modifier.weight(1f)) {
                Text((if (part.completed) "✓ " else "") + part.title, Modifier.fillMaxWidth())
            }
            IconButton(onClick = { actions.change(task.id) { it.withoutPart(part.id) } }) {
                Icon(Icons.Default.Close, contentDescription = "Remove part ${part.title}")
            }
        }
    }
    if (parts.size > 1) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Parts in order", Modifier.weight(1f))
        Switch(task.partsInOrder, onCheckedChange = { wanted ->
            refused = if (wanted) inOrderRefusal(task.id, tasks) else null
            if (refused == null) actions.change(task.id) { it.copy(partsInOrder = wanted) }
        })
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            title, { title = it; refused = null }, label = { Text("Add a part") }, singleLine = true,
            modifier = Modifier.weight(1f),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { addNew() }),
        )
        TextButton(enabled = title.isNotBlank(), onClick = { addNew() }) { Text("Add") }
    }
    val found = partCandidates(task, tasks, title)
    found.take(OFFERED).forEach { existing ->
        TextButton(onClick = { addExisting(existing.id) }) { Text("Use existing: ${existing.title}") }
    }
    if (found.size > OFFERED) Text("+${found.size - OFFERED}", style = MaterialTheme.typography.bodySmall)
    refused?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WaitingOnField(task: SyncTask, actions: PartsActions) {
    var text by remember(task.id, task.waitingOn) { mutableStateOf(task.waitingOn.orEmpty()) }
    var picking by remember(task.id) { mutableStateOf(false) }
    val zone = ZoneId.systemDefault()

    fun save(checkAgain: Long?) {
        val typed = text
        actions.change(task.id) { it.waitingOnText(typed, checkAgain) }
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            text, { text = it }, label = { Text("Waiting on") }, singleLine = true,
            modifier = Modifier.weight(1f),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { save(task.checkAgainEpochMillis) }),
        )
        if (text.trim() != task.waitingOn.orEmpty()) {
            TextButton(onClick = { save(task.checkAgainEpochMillis) }) { Text("Save") }
        }
    }
    if (text.isBlank()) return
    val day = task.checkAgainEpochMillis?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { picking = true }) {
            Text(day?.let { "Check again ${CHECK_DAY.format(it)}" } ?: "Check again on")
        }
        if (day != null) IconButton(onClick = { save(null) }) {
            Icon(Icons.Default.Close, contentDescription = "Clear the check again date")
        }
    }
    if (picking) {
        // The picker works in UTC midnights.
        val state = rememberDatePickerState((day ?: LocalDate.now()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        val picked = state.selectedDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(enabled = picked != null, onClick = {
                    picking = false
                    // A day with no time means by its end, as for a due date.
                    picked?.let { save(parseDueAt(it.toString()).atZone(zone).toInstant().toEpochMilli()) }
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
}
