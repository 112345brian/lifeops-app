package com.lifeops.briefing.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.lifeops.briefing.colourArgb
import com.lifeops.briefing.lists.LIST_PALETTE
import com.lifeops.briefing.lists.ListAction
import com.lifeops.briefing.lists.ListFate
import com.lifeops.briefing.lists.ListInfo
import com.lifeops.briefing.lists.listNameProblem
import com.lifeops.briefing.lists.nextColour
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.isInbox
import com.lifeops.briefing.sync.SyncTask
import kotlinx.coroutines.delay

/** Every list, for rows, blocks and pickers. Empty where none is provided. */
val LocalTaskLists = staticCompositionLocalOf<List<ListInfo>> { emptyList() }

/** The colour of the list called [name], or null. */
fun List<ListInfo>.colourOf(name: String?): Long? = firstOrNull { it.name == name }?.argb

/** The lists a picker offers: all of them, the empty ones too. */
@Composable
fun allListNames(tasks: List<SyncTask>): List<String> =
    (LocalTaskLists.current.map { it.name } + listNames(tasks)).distinct().sortedBy { it.lowercase() }

private const val UNDO_MS = 8_000L

/**
 * The lists: make, rename, recolour, set the hours their tasks follow, delete.
 * A delete is carried out only once its Undo has passed or the window closes, so
 * Undo loses nothing. [onAction] must outlive this window.
 */
@Composable
fun ListsDialog(
    lists: List<ListInfo>, tasks: List<SyncTask>, sets: HourSets, onAction: (ListAction) -> Unit, onDismiss: () -> Unit,
) {
    var editing by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<ListAction.Delete?>(null) }
    val act by rememberUpdatedState(onAction)
    fun commit() {
        val due = pending ?: return
        pending = null
        act(due)
    }
    LaunchedEffect(pending) {
        if (pending == null) return@LaunchedEffect
        delay(UNDO_MS)
        commit()
    }
    DisposableEffect(Unit) { onDispose { commit() } }

    val shown = lists.filter { it.name != pending?.name }
    Dialog(onDismissRequest = onDismiss) {
        Surface(Modifier.widthIn(max = 520.dp).fillMaxWidth(), shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(16.dp)) {
                Text("Lists", style = MaterialTheme.typography.titleLarge)
                Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                    if (shown.isEmpty() && !creating) Text("No lists yet", Modifier.padding(vertical = 12.dp))
                    shown.forEach { list ->
                        val open = tasks.count { it.listName == list.name && !it.completed }
                        Row(Modifier.fillMaxWidth().clickable {
                            creating = false
                            editing = list.name.takeIf { it != editing }
                        }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(14.dp).background(Color(list.argb), CircleShape))
                            Spacer(Modifier.width(12.dp))
                            Text(list.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            Text("$open open", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (editing == list.name) ListForm(
                            list, lists, sets, sets.lists[list.name].orEmpty(),
                            onSave = { name, colour, hours ->
                                editing = null
                                onAction(ListAction.Change(list.name, name, colour, hours))
                            },
                            onDelete = if (isInbox(list.name)) null else ({ deleting = list.name }),
                        )
                    }
                    if (creating) ListForm(
                        null, lists, sets, "",
                        onSave = { name, colour, hours ->
                            creating = false
                            onAction(ListAction.Create(name, colour, hours.orEmpty()))
                        },
                        onDelete = null,
                    )
                }
                pending?.let { gone ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Deleted ${gone.name}", Modifier.weight(1f))
                        TextButton(onClick = { pending = null }) { Text("Undo") }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { editing = null; creating = true }, enabled = !creating) { Text("New list") }
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
            }
        }
    }
    deleting?.let { name ->
        DeleteListDialog(name, tasks.count { it.listName == name && !it.completed },
            shown.map { it.name }.filter { it != name }, onCancel = { deleting = null }) { fate ->
            deleting = null
            editing = null
            commit()
            pending = ListAction.Delete(name, fate)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ListForm(
    list: ListInfo?, lists: List<ListInfo>, sets: HourSets, storedHours: String,
    /** Null hours: unchanged. */
    onSave: (name: String, colour: String, hours: String?) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var name by remember(list?.name) { mutableStateOf(list?.name.orEmpty()) }
    var colour by remember(list?.name) { mutableStateOf(list?.colour ?: nextColour(lists.map { it.colour })) }
    // A list's stored ids carry no "@"; the chips do.
    val was = if (storedHours == "any") com.lifeops.briefing.scheduling.ANY_TIME
    else storedHours.split(",").filter { it.isNotBlank() }.joinToString(",") { "@$it" }
    var hours by remember(list?.name) { mutableStateOf(was) }
    val fixed = list != null && isInbox(list.name)
    val problem = if (fixed) null else listNameProblem(name, lists, renaming = list?.name)
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), enabled = !fixed, singleLine = true,
            label = { Text("Name") }, isError = problem != null && name.isNotBlank(),
            supportingText = problem?.takeIf { name.isNotBlank() }?.let { { Text(it) } })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LIST_PALETTE.forEachIndexed { index, hex ->
                val picked = hex.equals(colour, ignoreCase = true)
                Box(Modifier.size(32.dp)
                    .border(2.dp, if (picked) MaterialTheme.colorScheme.onSurface else Color.Transparent, CircleShape)
                    .padding(5.dp).background(Color(colourArgb(hex)!!), CircleShape)
                    .selectable(selected = picked, onClick = { colour = hex })
                    .semantics { contentDescription = "Colour ${index + 1}" })
            }
        }
        Text("Scheduling hours for its tasks", style = MaterialTheme.typography.labelMedium)
        HourChips(sets, hours, { hours = it })
        Row {
            TextButton(onClick = { onSave(name, colour, hours.takeIf { it != was }) }, enabled = problem == null) {
                Text(if (list == null) "Create" else "Save")
            }
            onDelete?.let { TextButton(onClick = it) { Text("Delete list") } }
        }
    }
}

@Composable
private fun DeleteListDialog(
    name: String, open: Int, others: List<String>, onCancel: () -> Unit, onDelete: (ListFate) -> Unit,
) {
    var fate by remember { mutableStateOf<ListFate>(ListFate.Move()) }
    Dialog(onDismissRequest = onCancel) {
        Surface(Modifier.widthIn(max = 420.dp).fillMaxWidth(), shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(16.dp)) {
                Text("Delete $name?", style = MaterialTheme.typography.titleLarge)
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    @Composable
                    fun choice(label: String, of: ListFate) = Row(
                        Modifier.fillMaxWidth().selectable(selected = fate == of, onClick = { fate = of }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = fate == of, onClick = null, modifier = Modifier.padding(12.dp))
                        Text(label)
                    }
                    choice("Keep its tasks, in no list", ListFate.Move())
                    others.forEach { choice("Move its tasks to $it", ListFate.Move(it)) }
                    if (open > 0) choice("Delete its $open open ${if (open == 1) "task" else "tasks"}", ListFate.DeleteOpen)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onCancel) { Text("Cancel") }
                    TextButton(onClick = { onDelete(fate) }) { Text("Delete list") }
                }
            }
        }
    }
}
