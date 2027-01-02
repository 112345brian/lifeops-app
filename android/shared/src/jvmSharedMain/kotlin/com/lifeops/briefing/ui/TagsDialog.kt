package com.lifeops.briefing.ui

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.material3.Switch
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.lifeops.briefing.colourArgb
import com.lifeops.briefing.scheduling.ANY_TIME
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.isInbox
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tags.NO_PRIORITY
import com.lifeops.briefing.tags.TAG_PALETTE
import com.lifeops.briefing.tags.TagAction
import com.lifeops.briefing.tags.TagInfo
import com.lifeops.briefing.tags.nextColour
import com.lifeops.briefing.tags.tagNameProblem
import kotlinx.coroutines.delay

private const val UNDO_MS = 8_000L

private val TAG_LENGTHS = listOf(15L, 30L, 60L, 120L, 240L)

/** What the form of one tag holds when saved; null [hours] is unchanged. */
private data class TagValues(val name: String, val colour: String, val hours: String?, val priority: Int?, val minutes: Long?)

/** Which tags are listed as views; [TagsDialog] offers a switch for each where this is given. */
class TagShowing(val shown: (String) -> Boolean, val set: (String, Boolean) -> Unit)

val LocalTagShowing = staticCompositionLocalOf<TagShowing?> { null }

/**
 * The tags: make, rename, recolour, give hours, priority and length, delete.
 * A delete is carried out only once its Undo has passed or the window closes, so
 * Undo loses nothing. [onAction] must outlive this window.
 */
@Composable
fun TagsDialog(
    tags: List<TagInfo>, tasks: List<SyncTask>, sets: HourSets, onAction: (TagAction) -> Unit, onDismiss: () -> Unit,
) {
    var editing by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<TagAction.Delete?>(null) }
    val act by rememberUpdatedState(onAction)
    val showing = LocalTagShowing.current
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

    val shown = tags.filter { it.name != pending?.name }
    Dialog(onDismissRequest = onDismiss) {
        Surface(Modifier.widthIn(max = 520.dp).fillMaxWidth(), shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(16.dp)) {
                Text("Tags", style = MaterialTheme.typography.titleLarge)
                Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                    shown.forEach { tag ->
                        val open = tasks.count { tag.name in it.tags && !it.completed }
                        Row(Modifier.fillMaxWidth().clickable {
                            creating = false
                            editing = tag.name.takeIf { it != editing }
                        }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(14.dp).background(Color(tag.argb), CircleShape))
                            Spacer(Modifier.width(12.dp))
                            Text(tag.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            Text("$open", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            showing?.let { by ->
                                Spacer(Modifier.width(12.dp))
                                Switch(by.shown(tag.name), { by.set(tag.name, it) },
                                    Modifier.semantics { contentDescription = "Show ${tag.name}" })
                            }
                        }
                        if (editing == tag.name) TagForm(
                            tag, tags, sets, sets.tags[tag.name].orEmpty(),
                            onSave = { made ->
                                editing = null
                                onAction(TagAction.Change(tag.name, made.name, made.colour, made.hours,
                                    made.priority ?: NO_PRIORITY, made.minutes ?: 0))
                            },
                            onDelete = if (isInbox(tag.name)) null else ({
                                editing = null
                                commit()
                                pending = TagAction.Delete(tag.name)
                            }),
                        )
                    }
                    if (creating) TagForm(
                        null, tags, sets, "",
                        onSave = { made ->
                            creating = false
                            onAction(TagAction.Create(made.name, made.colour, made.hours.orEmpty(), made.priority, made.minutes))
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
                    IconButton(onClick = { editing = null; creating = true }, enabled = !creating) {
                        Icon(Icons.Default.Add, contentDescription = "New tag")
                    }
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagForm(
    tag: TagInfo?, tags: List<TagInfo>, sets: HourSets, storedHours: String,
    onSave: (TagValues) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var name by remember(tag?.name) { mutableStateOf(tag?.name.orEmpty()) }
    var colour by remember(tag?.name) { mutableStateOf(tag?.colour ?: nextColour(tags.map { it.colour })) }
    // A tag's stored ids carry no "@"; the wheel's do.
    val was = if (storedHours == "any") ANY_TIME
    else storedHours.split(",").filter { it.isNotBlank() }.joinToString(",") { "@$it" }
    var hours by remember(tag?.name) { mutableStateOf(was) }
    var priority by remember(tag?.name) { mutableStateOf(tag?.priority) }
    var minutes by remember(tag?.name) { mutableStateOf(tag?.minutes) }
    val fixed = tag != null && isInbox(tag.name)
    val problem = if (fixed) null else tagNameProblem(name, tags, renaming = tag?.name)
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), enabled = !fixed, singleLine = true,
            label = { Text("Name") }, isError = problem != null && name.isNotBlank(),
            supportingText = problem?.takeIf { name.isNotBlank() }?.let { { Text(it) } })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TAG_PALETTE.forEachIndexed { index, hex ->
                val picked = hex.equals(colour, ignoreCase = true)
                Box(Modifier.size(32.dp)
                    .border(2.dp, if (picked) MaterialTheme.colorScheme.onSurface else Color.Transparent, CircleShape)
                    .padding(5.dp).background(Color(colourArgb(hex)!!), CircleShape)
                    .selectable(selected = picked, onClick = { colour = hex })
                    .semantics { contentDescription = "Colour ${index + 1}" })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Hours", Modifier.weight(1f))
            HourWheel(sets, hours, { hours = it })
        }
        Text("Priority", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf<Pair<Int?, String>>(null to "–", -1 to "Low", 0 to "Normal", 1 to "High", 2 to "ASAP").forEach { (value, label) ->
                FilterChip(selected = priority == value, onClick = { priority = value }, label = { Text(label) })
            }
        }
        Text("Length", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = minutes == null, onClick = { minutes = null }, label = { Text("–") })
            (TAG_LENGTHS + listOfNotNull(tag?.minutes)).distinct().sorted().forEach { value ->
                FilterChip(selected = minutes == value, onClick = { minutes = value },
                    label = { Text(if (value % 60 == 0L) "${value / 60} h" else "$value min") })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onSave(TagValues(name, colour, hours.takeIf { it != was }, priority, minutes)) },
                enabled = problem == null) {
                Text(if (tag == null) "Create" else "Save")
            }
            Spacer(Modifier.weight(1f))
            onDelete?.let { IconButton(onClick = it) { Icon(Icons.Default.Delete, contentDescription = "Delete tag") } }
        }
    }
}
