package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.availability.dependencyChoices
import com.lifeops.briefing.sync.SyncTask

/** How many matches are listed before the search has to narrow them. */
private const val SHOWN = 8

/** The "Waits for" field of a new task's form. [id] is null for a task not saved yet, which nothing
 * can loop back to. Choices that would make a loop are never offered; saving still checks
 * (checkedDependencies). */
@Composable
fun DependencyField(id: String?, tasks: List<SyncTask>, chosen: List<String>, onChange: (List<String>) -> Unit) {
    val byId = remember(tasks) { tasks.associateBy { it.id } }
    // One whose task is gone holds nothing back, so it is not shown.
    val held = chosen.mapNotNull { byId[it] }
    val open = remember(id, tasks) {
        if (id == null) tasks.filterNot { it.completed }.sortedBy { it.title.lowercase() }
        else dependencyChoices(id, tasks).filterNot { it.completed }
    }
    WaitsList(
        id, "Waits for", held, open.filterNot { it.id in chosen },
        onRemove = { onChange(chosen - it.id) }, onPick = { onChange(chosen + it.id) },
    )
}

/** The one "Waits for" list: [held] with a remove button each, and a search of [choices] to add
 * more. [onOpen] shows one of them; [onNew] makes a new task of what was typed. */
@Composable
internal fun WaitsList(
    id: String?,
    header: String,
    held: List<SyncTask>,
    choices: List<SyncTask>,
    onRemove: (SyncTask) -> Unit,
    onPick: (SyncTask) -> Unit,
    onOpen: ((String) -> Unit)? = null,
    onNew: ((String) -> Unit)? = null,
) {
    var adding by remember(id) { mutableStateOf(false) }
    var query by remember(id) { mutableStateOf("") }
    val clean = query.replace("\u0000", "").trim()
    val offered = choices.isNotEmpty() || onNew != null

    fun addNew() {
        if (onNew == null || clean.isEmpty()) return
        onNew(clean)
        query = ""
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(header, Modifier.weight(1f))
            when {
                !offered -> if (held.isEmpty()) Text("None", Modifier.padding(end = 4.dp))
                !adding -> IconButton(onClick = { adding = true }) {
                    Icon(Icons.Default.Add, contentDescription = "Add a task to wait for")
                }
                else -> IconButton(onClick = { adding = false; query = "" }) {
                    Icon(Icons.Default.Close, contentDescription = "Cancel adding")
                }
            }
        }
        held.forEach { task ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                val title = (if (task.completed) "\u2713 " else "") + task.title
                val state = Modifier.semantics { stateDescription = if (task.completed) "Done" else "Not done" }
                if (onOpen == null) Text(title, Modifier.weight(1f).then(state))
                else TextButton(onClick = { onOpen(task.id) }, modifier = Modifier.weight(1f).then(state)) {
                    Text(title, Modifier.fillMaxWidth())
                }
                IconButton(onClick = { onRemove(task) }) {
                    Icon(Icons.Default.Close, contentDescription = "Stop waiting for ${task.title}")
                }
            }
        }
        if (adding && offered) {
            OutlinedTextField(
                query, { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                label = { Text(if (onNew == null) "Search tasks" else "Search or add a task") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { addNew() }),
            )
            if (onNew != null && clean.isNotEmpty()) {
                TextButton(onClick = { addNew() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Add new: $clean", Modifier.fillMaxWidth())
                }
            }
            val found = choices.filter { it.title.contains(clean, ignoreCase = true) }
            found.take(SHOWN).forEach { task ->
                TextButton(onClick = { onPick(task); adding = false; query = "" },
                    modifier = Modifier.fillMaxWidth()) {
                    Text((listOf(task.title) + task.tags).joinToString(" \u00B7 "), Modifier.fillMaxWidth())
                }
            }
            if (found.isEmpty() && onNew == null) Text("No match", style = MaterialTheme.typography.bodySmall)
            if (found.size > SHOWN) Text("+${found.size - SHOWN}", style = MaterialTheme.typography.bodySmall)
        }
    }
}
