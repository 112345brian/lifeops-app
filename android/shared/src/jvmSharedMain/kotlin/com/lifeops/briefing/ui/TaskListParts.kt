package com.lifeops.briefing.ui

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.unit.sp
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.lifeops.briefing.calendar.CalEvent
import com.lifeops.briefing.calendar.Urgency
import com.lifeops.briefing.sync.SyncTask
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

@Composable
private fun toneColour(tone: DueTone): Color {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    return when (tone) {
        DueTone.LATE -> Urgency.LATE.text(dark)
        DueTone.TIGHT -> Urgency.SOON.text(dark)
        DueTone.FITS -> Urgency.ON_TIME.text(dark)
        DueTone.NONE -> MaterialTheme.colorScheme.onSurfaceVariant
    }
}

/** The test tag of a row's tag colour. */
const val TAG_DOT = "tag-colour"

/**
 * One line of a task list: a circle to finish it, then the title, when it is due and
 * how long it takes. While [selecting], a square that picks it instead. A Ctrl or
 * Shift click picks it too.
 */
@Composable
fun TaskLine(
    title: String, done: Boolean, due: String?, tone: DueTone, duration: String?, rest: String,
    warning: String?, enabled: Boolean, onToggle: () -> Unit, onOpen: () -> Unit,
    colour: Long? = null, selecting: Boolean = false, selected: Boolean = false, onSelect: () -> Unit = {},
    /** A Shift click, which picks every row since the last one picked; null picks just this one. */
    onRange: (() -> Unit)? = null,
    /** The row's one control at its end; see [FixButton]. */
    fix: (@Composable () -> Unit)? = null,
) {
    val window = LocalWindowInfo.current
    Row(Modifier.fillMaxWidth()
        .background(if (selected) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surface)
        .clickable {
            val keys = window.keyboardModifiers
            when {
                keys.isShiftPressed && onRange != null -> onRange()
                selecting || keys.isCtrlPressed || keys.isShiftPressed -> onSelect()
                else -> onOpen()
            }
        }
        .padding(vertical = 6.dp)) {
        if (selecting) PickBox(selected, "Select $title") {
            if (window.keyboardModifiers.isShiftPressed && onRange != null) onRange() else onSelect()
        }
        // Never the tag's colour: a red ring reads as late. That colour is the dot under the title.
        else RoundCheck(done, MaterialTheme.colorScheme.outline, "Done: $title", enabled, onClick = onToggle)
        Column(Modifier.weight(1f).padding(top = 10.dp, start = 4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            val error = MaterialTheme.colorScheme.error
            val quiet = MaterialTheme.colorScheme.onSurfaceVariant
            val dueColour = toneColour(tone)
            val parts = listOfNotNull(
                warning?.let { it to error }, due?.let { it to dueColour }, duration?.let { it to quiet },
            )
            if (parts.isNotEmpty() || rest.isNotEmpty() || colour != null) Text(
                buildAnnotatedString {
                    fun separator() {
                        if (length > 0) withStyle(SpanStyle(color = quiet)) { append(" \u00b7 ") }
                    }
                    parts.forEach { (text, colour) ->
                        separator()
                        withStyle(SpanStyle(color = colour)) { append(text) }
                    }
                    if (rest.isNotEmpty() || colour != null) separator()
                    // The dot sits against the tags it stands for.
                    if (colour != null) {
                        appendInlineContent(TAG_DOT, " ")
                        if (rest.isNotEmpty()) append(" ")
                    }
                    withStyle(SpanStyle(color = quiet)) { append(rest) }
                },
                inlineContent = if (colour == null) emptyMap() else mapOf(
                    TAG_DOT to InlineTextContent(Placeholder(8.sp, 8.sp, PlaceholderVerticalAlign.TextCenter)) {
                        Box(Modifier.fillMaxSize().background(Color(colour), CircleShape).testTag(TAG_DOT))
                    },
                ),
                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        fix?.invoke()
    }
}

/** Picking several things, not finishing them: the square box. */
@Composable
fun PickBox(picked: Boolean, label: String, onToggle: () -> Unit) {
    Box(
        Modifier.size(48.dp).toggleable(value = picked, role = Role.Checkbox) { onToggle() }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Checkbox(picked, onCheckedChange = null) }
}

private enum class Menu { NONE, TAG, PRIORITY, DUE, START }

/** What can be done with the picked tasks. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SelectionBar(
    count: Int, tags: List<String>, enabled: Boolean,
    onSelectAll: () -> Unit, onBulk: (Bulk) -> Unit, onClose: () -> Unit,
) {
    var menu by remember { mutableStateOf(Menu.NONE) }
    val any = enabled && count > 0
    // A button may keep the click it was first given, so the latest is looked up when pressed.
    val act by rememberUpdatedState(onBulk)
    fun pick(bulk: Bulk) {
        menu = Menu.NONE
        act(bulk)
    }
    FlowRow(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text("$count selected", Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.titleSmall)
        TextButton(onClick = onSelectAll) { Text("Select all") }
        TextButton(enabled = any, onClick = { pick(Bulk.Complete) }) { Text("Complete") }
        Box {
            TextButton(enabled = any, onClick = { menu = Menu.TAG }) { Text("Tag") }
            DropdownMenu(menu == Menu.TAG, { menu = Menu.NONE }) {
                DropdownMenuItem(text = { Text("No tags") }, onClick = { pick(Bulk.Tag(null)) })
                tags.forEach { name -> DropdownMenuItem(text = { Text(name) }, onClick = { pick(Bulk.Tag(name)) }) }
            }
        }
        Box {
            TextButton(enabled = any, onClick = { menu = Menu.PRIORITY }) { Text("Priority") }
            DropdownMenu(menu == Menu.PRIORITY, { menu = Menu.NONE }) {
                listOf("ASAP" to 2, "High" to 1, "Normal" to 0, "Low" to -1).forEach { (name, value) ->
                    DropdownMenuItem(text = { Text(name) }, onClick = { pick(Bulk.Priority(value)) })
                }
            }
        }
        TextButton(enabled = any, onClick = { menu = Menu.DUE }) { Text("Due date") }
        TextButton(enabled = any, onClick = { menu = Menu.START }) { Text("Can be started") }
        TextButton(enabled = any, onClick = { pick(Bulk.Delete) }) { Text("Delete") }
        TextButton(onClick = onClose) { Text("Cancel selection") }
    }
    if (menu == Menu.DUE) {
        DayDialog("No due date", onNone = { pick(Bulk.DueOn(null)) }, onDismiss = { menu = Menu.NONE }) { day, _ ->
            pick(Bulk.DueOn(day))
        }
    }
    if (menu == Menu.START) {
        DayDialog("Now", onNone = { pick(Bulk.StartAt(null)) }, onDismiss = { menu = Menu.NONE }, withTime = true) { day, time ->
            pick(Bulk.StartAt(day.atTime(time).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()))
        }
    }
}

/** Picks a day, and a time of day when [withTime]; [none] is the answer without either. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DayDialog(
    none: String, onNone: () -> Unit, onDismiss: () -> Unit, withTime: Boolean = false,
    onPick: (LocalDate, LocalTime) -> Unit,
) {
    // The picker works in UTC midnights.
    val state = rememberDatePickerState(LocalDate.now().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    var time by remember { mutableStateOf(LocalTime.of(9, 0)) }
    val day = state.selectedDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(enabled = day != null, onClick = { onPick(day!!, time) }) {
                Text("OK")
            }
        },
        dismissButton = {
            TextButton(onClick = onNone) { Text(none) }
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    ) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            DatePicker(state)
            if (withTime) Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Time")
                ClockButton(time) { time = it }
            }
        }
    }
}

/** Asked when a drag puts [title] across a due date. */
@Composable
fun CrossDueDialog(title: String, change: DueChange, onChange: () -> Unit, onKeep: () -> Unit, onCancel: () -> Unit) {
    val words = change.due?.let {
        DateTimeFormatter.ofPattern("EEE MMM d, h:mm a").format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()))
    }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Change the due date?") },
        text = {
            Text("\"$title\" was moved across a due date. " +
                if (words == null) "Remove its due date?" else "Make it due $words?")
        },
        confirmButton = { TextButton(onClick = onChange) { Text("Change date") } },
        dismissButton = {
            TextButton(onClick = onKeep) { Text("Keep date") }
            TextButton(onClick = onCancel) { Text("Cancel") }
        },
    )
}

private const val SHOWN_RESULTS = 50

/** Finds a task by its title, notes or location. */
@Composable
fun SearchDialog(
    tasks: List<SyncTask>, onPick: (String) -> Unit, onDismiss: () -> Unit,
    /** Other things to go to by name, each with how to get there. */
    places: List<Pair<String, () -> Unit>> = emptyList(),
    /** Calendar events, found by title or location. */
    events: List<CalEvent> = emptyList(),
    /** Null where an event cannot be opened from here. */
    onEvent: ((CalEvent) -> Unit)? = null,
) {
    var query by remember { mutableStateOf("") }
    val found = remember(tasks, query) { searchTasks(tasks, query) }
    val foundEvents = remember(events, query) { searchEvents(events, query, Instant.now()) }
    val named = if (query.isBlank()) emptyList() else places.filter { it.first.contains(query.trim(), ignoreCase = true) }
    val focus = remember { FocusRequester() }
    Dialog(onDismissRequest = onDismiss) {
        Surface(Modifier.widthIn(max = 520.dp).fillMaxWidth(), shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(16.dp)) {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().focusRequester(focus),
                    label = { Text(if (events.isEmpty()) "Search tasks" else "Search tasks and events") }, singleLine = true)
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    if (query.isNotBlank() && found.isEmpty() && foundEvents.isEmpty() && named.isEmpty()) {
                        Text("Nothing found", Modifier.padding(vertical = 12.dp))
                    }
                    named.forEach { (name, go) ->
                        Text("Go to $name", Modifier.fillMaxWidth().clickable(onClick = go).padding(vertical = 10.dp),
                            style = MaterialTheme.typography.bodyLarge)
                    }
                    found.take(SHOWN_RESULTS).forEach { task ->
                        Column(Modifier.fillMaxWidth().clickable { onPick(task.id) }.padding(vertical = 10.dp)) {
                            Text(task.title, style = MaterialTheme.typography.bodyLarge)
                            val about = task.tags.map { "#$it" } + listOfNotNull("Completed".takeIf { task.completed })
                            if (about.isNotEmpty()) Text(about.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (found.size > SHOWN_RESULTS) Text("${found.size - SHOWN_RESULTS} more",
                        style = MaterialTheme.typography.bodySmall)
                    foundEvents.take(SHOWN_RESULTS).forEach { event ->
                        Column(Modifier.fillMaxWidth()
                            .then(if (onEvent == null) Modifier else Modifier.clickable { onEvent(event) })
                            .padding(vertical = 10.dp)) {
                            Text(event.title, style = MaterialTheme.typography.bodyLarge)
                            val start = event.span.start.atZone(ZoneId.systemDefault())
                            val day = DateTimeFormatter.ofPattern(
                                if (event.allDay) "EEE, MMM d, yyyy" else "EEE, MMM d, yyyy, h:mm a").format(start)
                            Text(listOfNotNull("Event", day, event.location).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (foundEvents.size > SHOWN_RESULTS) Text("${foundEvents.size - SHOWN_RESULTS} more events",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}
