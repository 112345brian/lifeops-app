package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.availability.dependencyChoices
import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.availability.reaches
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.Blocker
import com.lifeops.briefing.tasks.DefaultPartRules
import com.lifeops.briefing.tasks.LinkResult
import com.lifeops.briefing.tasks.parseDueAt
import com.lifeops.briefing.tasks.partIds
import com.lifeops.briefing.tasks.withPart
import com.lifeops.briefing.tasks.withoutPart
import org.json.JSONArray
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

private const val MAX_WAITING_TEXT = 200

private val CHECK_DAY = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.US)

/** [this] waiting on [text] and asked about again at [checkAgain]; blank text is nothing, and
 * then there is nothing to ask about. */
internal fun SyncTask.waitingOnText(text: String, checkAgain: Long?): SyncTask {
    val clean = text.replace("\u0000", "").trim().take(MAX_WAITING_TEXT).ifEmpty { null }
    return copy(waitingOn = clean, checkAgainEpochMillis = checkAgain.takeIf { clean != null })
}

/** Why a task is blocked, one line for each reason. [tasks] gives the names. */
fun blockerWords(blockers: List<Blocker>, tasks: List<SyncTask>): List<String> {
    val titles = tasks.associate { it.id to it.title }
    // A part and a task waited for are the same thing, named once.
    val waits = blockers.mapNotNull {
        when (it) {
            is Blocker.OpenPart -> it.id
            is Blocker.WaitsFor -> it.id
            else -> null
        }
    }.distinct()
    return listOfNotNull(waits.takeIf { it.isNotEmpty() }?.joinToString(", ", "Waits for ") { titles[it] ?: it }) +
        blockers.filterIsInstance<Blocker.EarlierPart>().map { "After ${titles[it.id] ?: it.id}" }.distinct() +
        blockers.filterIsInstance<Blocker.WaitingOn>().map { "Waiting on ${it.text}" }
}

/** Everything [task] waits for, however the link is stored, done ones too. */
internal fun waitedFor(task: SyncTask, tasks: List<SyncTask>): List<SyncTask> {
    val byId = tasks.associateBy { it.id }
    val ids = DefaultPartRules.parts(task.id, tasks).map { it.id } + task.partIds + dependencyIds(task.dependenciesJson)
    return ids.distinct().filter { it != task.id }.mapNotNull { byId[it] }
}

/** Open tasks that [task] could also wait for; none that would make a loop. */
internal fun waitCandidates(task: SyncTask, tasks: List<SyncTask>): List<SyncTask> {
    val had = waitedFor(task, tasks).mapTo(HashSet()) { it.id }
    return dependencyChoices(task.id, tasks).filter { !it.completed && it.id != task.id && it.id !in had }
}

/** [this] no longer waiting for [id], however the link is stored. */
internal fun SyncTask.withoutWait(id: String): SyncTask {
    val waits = dependencyIds(dependenciesJson)
    val unlinked = withoutPart(id)
    return if (id !in waits) unlinked else unlinked.copy(dependenciesJson = JSONArray(waits - id).toString())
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

/** What a task waits for and what it is waiting on, on the task form of both apps. [tasks] is
 * every task. A change is saved at once. */
@Composable
fun PartsSection(task: SyncTask, tasks: List<SyncTask>, actions: PartsActions) {
    if (!PARTS_SECTION_READY) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        WaitedFor(task, tasks, actions)
        val blockers = remember(task.id, tasks) { DefaultPartRules.blockers(task.id, tasks) }
        // What is waited for is listed above and what is waited on has its own field below.
        blockerWords(blockers.filterIsInstance<Blocker.EarlierPart>(), tasks).forEach {
            Text(it, style = MaterialTheme.typography.bodySmall)
        }
        if (!task.completed) WaitingOnField(task, actions)
    }
}

@Composable
private fun WaitedFor(task: SyncTask, tasks: List<SyncTask>, actions: PartsActions) {
    val held = remember(task, tasks) { waitedFor(task, tasks) }
    val choices = remember(task, tasks) { waitCandidates(task, tasks) }
    var refused by remember(task.id) { mutableStateOf<String?>(null) }

    fun addExisting(id: String) {
        when (val result = DefaultPartRules.addPart(task.id, id, tasks)) {
            is LinkResult.Refused -> refused = result.why
            is LinkResult.Done -> {
                // Added to the task as it is when saved, so that nothing else is undone.
                if (result.changed.isNotEmpty()) actions.change(task.id) { it.withPart(id) }
                refused = null
            }
        }
    }

    val count = if (held.isEmpty()) "" else " \u00B7 ${held.count { it.completed }} of ${held.size} done"
    WaitsList(
        task.id, "Waits for$count", held, choices,
        onRemove = { gone -> refused = null; actions.change(task.id) { it.withoutWait(gone.id) } },
        onPick = { addExisting(it.id) },
        onOpen = actions::open,
        onNew = { refused = null; actions.add(task.id, it) },
    )
    if (held.size > 1) Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(task.partsInOrder, role = Role.Switch) { wanted ->
            refused = if (wanted) inOrderRefusal(task.id, tasks) else null
            if (refused == null) actions.change(task.id) { it.copy(partsInOrder = wanted) }
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("In order", Modifier.weight(1f))
        Switch(task.partsInOrder, onCheckedChange = null)
    }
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
