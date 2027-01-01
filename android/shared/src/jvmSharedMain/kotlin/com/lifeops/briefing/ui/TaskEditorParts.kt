package com.lifeops.briefing.ui

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lifeops.briefing.calendar.CalCalendar
import com.lifeops.briefing.calendar.NewEvent
import com.lifeops.briefing.calendar.Repeat
import com.lifeops.briefing.calendar.allDaySpan
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.scheduling.TimeSpan
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/* Pieces of the item panel that the phone and the computer draw alike. */

/** Where the form can put an event. [add] says whether it was taken. */
class EventSink(val calendars: List<CalCalendar>, val add: (calendarId: Long, event: NewEvent) -> Boolean)

/** The Event/Task switch. */
@Composable
fun KindSwitch(event: Boolean, onChange: (Boolean) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = event, onClick = { onChange(true) }, label = { Text("Event") })
        FilterChip(selected = !event, onClick = { onChange(false) }, label = { Text("Task") })
    }
}

/** What the form holds for an event besides its title and location. */
data class EventDraft(
    val start: LocalDateTime,
    val end: LocalDateTime,
    val allDay: Boolean = false,
    val repeat: Repeat = Repeat.NEVER,
    /** Null: the first that can be written. */
    val calendarId: Long? = null,
) {
    /** Null when the end is not after the start. */
    fun toEvent(title: String, location: String, zone: ZoneId): NewEvent? {
        val span = if (allDay) {
            val days = ChronoUnit.DAYS.between(start.toLocalDate(), end.toLocalDate()) + 1
            if (days < 1) return null
            allDaySpan(start.toLocalDate(), days.toInt(), zone)
        } else {
            if (end <= start) return null
            TimeSpan(start.atZone(zone).toInstant(), end.atZone(zone).toInstant())
        }
        return NewEvent(title.trim(), span, allDay, location.trim(), repeat, busy = !allDay)
    }

    companion object {
        /** The next whole hour, for an hour. */
        fun at(now: LocalDateTime): EventDraft =
            now.truncatedTo(ChronoUnit.HOURS).plusHours(1).let { EventDraft(it, it.plusHours(1)) }
    }
}

/** An event's fields. The date and time buttons are each platform's own. */
@Composable
fun EventFields(
    draft: EventDraft,
    calendars: List<CalCalendar>,
    date: @Composable (LocalDate, (LocalDate) -> Unit) -> Unit,
    time: @Composable (LocalTime, (LocalTime) -> Unit) -> Unit,
    onChange: (EventDraft) -> Unit,
) {
    var choosing by remember { mutableStateOf(false) }
    var repeating by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box {
            TextButton(onClick = { choosing = true }) {
                Text("Calendar: " + (calendars.find { it.id == draft.calendarId } ?: calendars.first()).name)
            }
            DropdownMenu(choosing, onDismissRequest = { choosing = false }) {
                calendars.forEach {
                    DropdownMenuItem(text = { Text(it.name) }, onClick = { choosing = false; onChange(draft.copy(calendarId = it.id)) })
                }
            }
        }
        SwitchRow("All day", draft.allDay) { onChange(draft.copy(allDay = it)) }
        // A new start keeps the length.
        fun move(to: LocalDateTime) = onChange(draft.copy(start = to, end = to.plus(Duration.between(draft.start, draft.end))))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Starts", Modifier.weight(1f))
            date(draft.start.toLocalDate()) { move(it.atTime(draft.start.toLocalTime())) }
            if (!draft.allDay) time(draft.start.toLocalTime()) { move(draft.start.toLocalDate().atTime(it)) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Ends", Modifier.weight(1f))
            date(draft.end.toLocalDate()) { onChange(draft.copy(end = it.atTime(draft.end.toLocalTime()))) }
            if (!draft.allDay) time(draft.end.toLocalTime()) { onChange(draft.copy(end = draft.end.toLocalDate().atTime(it))) }
        }
        Box {
            TextButton(onClick = { repeating = true }) { Text("Repeat: " + draft.repeat.label) }
            DropdownMenu(repeating, onDismissRequest = { repeating = false }) {
                Repeat.entries.forEach {
                    DropdownMenuItem(text = { Text(it.label) }, onClick = { repeating = false; onChange(draft.copy(repeat = it)) })
                }
            }
        }
    }
}

/** The state of the task, above its title. */
@Composable
fun StatusPill(text: String) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.extraLarge) {
        Text(text, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
    }
}

/** The overflow menu. [autoIgnore] is null where the task does not repeat. Delete asks first. */
@Composable
fun PanelMenu(
    autoIgnore: Boolean?, onAutoIgnore: (Boolean) -> Unit, onDuplicate: () -> Unit, onDelete: () -> Unit,
    /** Null where no calendar can take an event. */
    onConvert: (() -> Unit)? = null,
) {
    var open by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, Modifier.semantics { contentDescription = "More actions" }) { Text("\u22EE") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Duplicate") }, onClick = { open = false; onDuplicate() })
            if (autoIgnore != null) DropdownMenuItem(
                text = { Text(if (autoIgnore) "Turn auto-ignore off" else "Turn auto-ignore on") },
                onClick = { open = false; onAutoIgnore(!autoIgnore) },
            )
            if (onConvert != null) DropdownMenuItem(text = { Text("Convert to event") }, onClick = { open = false; onConvert() })
            DropdownMenuItem(text = { Text("Delete task") }, onClick = { open = false; confirming = true })
        }
    }
    if (confirming) AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text("Delete this task?") },
        text = { Text("It and its logged progress will be removed.") },
        confirmButton = { TextButton(onClick = { confirming = false; onDelete() }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text("Keep") } },
    )
}

@Composable
fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** Fixed schedule or counted from done, and for the latter when the next one can be started.
 * Without a due date ([dated] false) every repeat counts from done and waits for its day. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HabitChoices(
    rule: Recurrence, start: NextStart, dated: Boolean, offerNotBefore: Boolean,
    onAfterDone: (Boolean) -> Unit, onStart: (NextStart) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (dated) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !rule.afterDone, onClick = { onAfterDone(false) }, label = { Text("On schedule") })
            FilterChip(selected = rule.afterDone, onClick = { onAfterDone(true) }, label = { Text("After done") })
        }
        if (dated && !rule.afterDone) return@Column
        Text(habitSentence(rule, start, dated), style = MaterialTheme.typography.bodySmall)
        if (dated) {
            Text("Next one can be started", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = start == NextStart.NEXT_DAY, onClick = { onStart(NextStart.NEXT_DAY) },
                    label = { Text("From the next day") })
                if (offerNotBefore) FilterChip(selected = start == NextStart.NOT_BEFORE,
                    onClick = { onStart(NextStart.NOT_BEFORE) }, label = { Text(notBeforeLabel(rule)) })
            }
        }
    }
}

/** The phone's panel: a drawer from the bottom. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskDrawer(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        content()
    }
}

/** The computer's panel: 340 wide, over whatever is open, moved by its top edge. */
@Composable
fun FloatingPanel(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var moved by remember { mutableStateOf(Offset.Zero) }
        Surface(
            Modifier.offset { IntOffset(moved.x.roundToInt(), moved.y.roundToInt()) }.width(340.dp).padding(vertical = 24.dp),
            shape = MaterialTheme.shapes.large, shadowElevation = 8.dp,
        ) {
            Column {
                Box(Modifier.fillMaxWidth().height(16.dp).pointerInput(Unit) {
                    detectDragGestures { change, by -> change.consume(); moved += by }
                }, contentAlignment = Alignment.Center) {
                    Surface(Modifier.width(32.dp).height(4.dp), color = MaterialTheme.colorScheme.outlineVariant,
                        shape = MaterialTheme.shapes.extraSmall) {}
                }
                content()
            }
        }
    }
}
