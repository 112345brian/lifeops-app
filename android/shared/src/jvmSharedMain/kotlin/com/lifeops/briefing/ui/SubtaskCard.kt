package com.lifeops.briefing.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.durationWords
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.DefaultPartRules
import com.lifeops.briefing.tasks.LinkResult
import com.lifeops.briefing.tasks.TreeRow
import com.lifeops.briefing.tasks.indentParent
import com.lifeops.briefing.tasks.taskTree
import com.lifeops.briefing.tasks.treeHours
import com.lifeops.briefing.tasks.treeRows

/** How far each level stands in; deeper than [DEEPEST] stands no further in, so a row keeps its room. */
private val LEVEL = 24.dp
private const val DEEPEST = 4

/** A change to where subtasks are, made on every task as they are when it is saved. A change
 * that cannot be made any more changes nothing. */
internal fun moved(all: List<SyncTask>, change: (List<SyncTask>) -> LinkResult): List<SyncTask> {
    val done = change(all) as? LinkResult.Done ?: return all
    val by = done.changed.associateBy { it.id }
    return all.map { by[it.id] ?: it }
}

/** [id] made the last subtask of the one before it. */
internal fun indented(all: List<SyncTask>, id: String): List<SyncTask> {
    val under = indentParent(id, all) ?: return all
    return moved(all) { DefaultPartRules.addPart(under, id, it) }
}

/** [id] moved up a level, to stand just after the one it was under. */
internal fun outdented(all: List<SyncTask>, id: String): List<SyncTask> {
    val tree = taskTree(all)
    val parent = tree.parent(id) ?: return all
    val above = tree.parent(parent) ?: return moved(all) { DefaultPartRules.removePart(parent, id, it) }
    val siblings = tree.children(above)
    val before = siblings.getOrNull(siblings.indexOf(parent) + 1)
    return moved(all) { DefaultPartRules.addPart(above, id, it, before) }
}

/** The tree under [task], on the task form of both apps. [tasks] is every task. A change is
 * saved at once. */
@Composable
fun SubtaskCard(task: SyncTask, tasks: List<SyncTask>, actions: PartsActions) {
    val rows = remember(task.id, tasks) { treeRows(task.id, tasks) }
    // The task a new one is being typed under.
    var adding by remember(task.id) { mutableStateOf<String?>(null) }
    var refused by remember(task.id) { mutableStateOf<String?>(null) }

    SettingCard(FormIcons.Subtasks) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Subtasks", Modifier.weight(1f))
            if (rows.isNotEmpty()) {
                val left = remember(task.id, tasks) { treeHours(task.id, tasks).remainingMillis }
                val done = rows.count { it.task.completed }
                Text(
                    "$done/${rows.size}" + if (left > 0) " \u00B7 ${durationWords(left)}" else "",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = { adding = if (adding == task.id) null else task.id }) {
                if (adding == task.id) Icon(Icons.Default.Close, contentDescription = "Cancel adding")
                else Icon(Icons.Default.Add, contentDescription = "Add a subtask")
            }
        }
        rows.forEach { row ->
            SubtaskRow(row, tasks, actions, onAdd = { adding = row.task.id })
            if (adding == row.task.id) {
                NewSubtask(row.depth + 1, onClose = { adding = null }) { actions.add(row.task.id, it) }
            }
        }
        if (adding == task.id) NewSubtask(0, onClose = { adding = null }) { actions.add(task.id, it) }
        if (taskTree(tasks).children(task.id).size > 1) {
            SwitchRow("In order", task.partsInOrder) { wanted ->
                refused = if (wanted) inOrderRefusal(task.id, tasks) else null
                if (refused == null) actions.change(task.id) { it.copy(partsInOrder = wanted) }
            }
        }
        refused?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun SubtaskRow(row: TreeRow, tasks: List<SyncTask>, actions: PartsActions, onAdd: () -> Unit) {
    val (task, depth) = row
    var menu by remember(task.id) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.width(LEVEL * depth.coerceAtMost(DEEPEST)))
        RoundCheck(task.completed, colors.onSurfaceVariant, "Done: ${task.title}") {
            actions.setDone(task.id, !task.completed)
        }
        Box(
            Modifier.weight(1f).heightIn(min = 48.dp)
                .clickable(onClickLabel = "Open ${task.title}") { actions.open(task.id) }
                .semantics { stateDescription = if (task.completed) "Done" else "Not done" },
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                task.title, Modifier.padding(vertical = 4.dp),
                color = if (task.completed) colors.onSurfaceVariant else colors.onSurface,
                textDecoration = if (task.completed) TextDecoration.LineThrough else null,
            )
        }
        if (!task.completed && !task.noOwnWork && task.remainingDurationMillis > 0) {
            Text(
                durationWords(task.remainingDurationMillis), Modifier.padding(start = 8.dp),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
            )
        }
        Box {
            IconButton(onClick = { menu = true }) {
                Icon(FormIcons.MoreHoriz, contentDescription = "Move ${task.title}")
            }
            EditorMenu(menu, { menu = false }) {
                MenuChoice("Add subtask") { menu = false; onAdd() }
                if (indentParent(task.id, tasks) != null) {
                    MenuChoice("Indent") { menu = false; actions.tree { indented(it, task.id) } }
                }
                if (depth > 0) MenuChoice("Outdent") { menu = false; actions.tree { outdented(it, task.id) } }
                MenuChoice("Remove from subtasks") {
                    menu = false
                    val parent = taskTree(tasks).parent(task.id) ?: return@MenuChoice
                    actions.tree { all -> moved(all) { DefaultPartRules.removePart(parent, task.id, it) } }
                }
            }
        }
    }
}

/** The line a new subtask is typed on. Enter adds it and waits for the next; on an empty line
 * it closes. */
@Composable
private fun NewSubtask(depth: Int, onClose: () -> Unit, onAdd: (String) -> Unit) {
    var title by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.width(LEVEL * depth.coerceAtMost(DEEPEST)))
        OutlinedTextField(
            title, { title = it }, singleLine = true, label = { Text("Subtask") },
            modifier = Modifier.weight(1f).focusRequester(focus),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = {
                val clean = title.replace("\u0000", "").trim()
                if (clean.isEmpty()) return@KeyboardActions onClose()
                onAdd(clean)
                title = ""
            }),
        )
    }
}
