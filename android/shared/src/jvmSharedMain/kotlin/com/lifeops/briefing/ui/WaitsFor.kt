package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.availability.dependencyChoices
import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.sync.SyncTask

/** Picks what [task] waits for, the same on phone and computer. [onChange] gets the whole new list. */
@Composable
fun WaitsFor(task: SyncTask, tasks: List<SyncTask>, onChange: (List<String>) -> Unit) {
    var open by remember(task.id) { mutableStateOf(false) }
    val choices = remember(task, tasks) { dependencyChoices(task.id, tasks) }
    if (choices.isEmpty()) return
    val chosen = dependencyIds(task.dependenciesJson)
    Box {
        TextButton(onClick = { open = true }) { Text("Waits for") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { choice ->
                DropdownMenuItem(
                    text = { Text((if (choice.id in chosen) "✓ " else "") + choice.title) },
                    onClick = {
                        open = false
                        onChange(if (choice.id in chosen) chosen - choice.id else chosen + choice.id)
                    },
                )
            }
        }
    }
}

/** How many matches are listed before the search has to narrow them. */
private const val SHOWN = 8

/** The "Waits for" field of the task form: what is chosen, each with a remove button, and a search
 * to add more. [id] is null for a task not saved yet, which nothing can loop back to. Choices that
 * would make a loop are never offered; saving still checks (checkedDependencies). */
@Composable
fun DependencyField(id: String?, tasks: List<SyncTask>, chosen: List<String>, onChange: (List<String>) -> Unit) {
    var adding by remember(id) { mutableStateOf(false) }
    var query by remember(id) { mutableStateOf("") }
    val byId = remember(tasks) { tasks.associateBy { it.id } }
    // One whose task is gone holds nothing back, so it is not shown.
    val held = chosen.mapNotNull { byId[it] }
    val open = remember(id, tasks) {
        if (id == null) tasks.filterNot { it.completed }.sortedBy { it.title.lowercase() }
        else dependencyChoices(id, tasks).filterNot { it.completed }
    }
    val choices = open.filterNot { it.id in chosen }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Waits for", style = MaterialTheme.typography.titleSmall)
        Text(if (held.isEmpty()) "Nothing. It can be scheduled any time." else "Scheduled only after these are done.",
            style = MaterialTheme.typography.bodySmall)
        held.forEach { task ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(task.title + if (task.completed) " (done)" else "", Modifier.weight(1f))
                TextButton(onClick = { onChange(chosen - task.id) },
                    modifier = Modifier.semantics { contentDescription = "Stop waiting for ${task.title}" }) { Text("Remove") }
            }
        }
        if (choices.isEmpty()) {
            val others = tasks.any { !it.completed && it.id != id && it.id !in chosen }
            Text(when {
                others -> "The other open tasks already wait for this one, so choosing one would make a loop."
                held.isEmpty() -> "There is no other open task to wait for yet. Add one first."
                else -> "There is no other open task to add."
            }, style = MaterialTheme.typography.bodySmall)
        } else if (!adding) {
            TextButton(onClick = { adding = true }) { Text("Add a task to wait for") }
        } else {
            OutlinedTextField(query, { query = it }, label = { Text("Search tasks") }, singleLine = true,
                modifier = Modifier.fillMaxWidth())
            val found = choices.filter { it.title.contains(query.trim(), ignoreCase = true) }
            found.take(SHOWN).forEach { task ->
                TextButton(onClick = { onChange(chosen + task.id); adding = false; query = "" },
                    modifier = Modifier.fillMaxWidth()) {
                    Text(listOfNotNull(task.title, task.listName).joinToString(" \u00B7 "), Modifier.fillMaxWidth())
                }
            }
            if (found.isEmpty()) Text("No open task matches.", style = MaterialTheme.typography.bodySmall)
            if (found.size > SHOWN) Text("${found.size - SHOWN} more. Type to narrow.",
                style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { adding = false; query = "" }) { Text("Cancel adding") }
        }
    }
}
