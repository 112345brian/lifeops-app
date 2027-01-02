package com.lifeops.briefing.ui

import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import com.lifeops.briefing.calendar.MAX_TRAVEL
import kotlinx.coroutines.launch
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
import com.lifeops.briefing.tags.TagInfo
import com.lifeops.briefing.tags.cleanTags
import com.lifeops.briefing.tags.tagMinutes
import com.lifeops.briefing.tasks.takeTags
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
    /** Null: busy unless it lasts all day, as calendars do it. */
    val busy: Boolean? = null,
    val travelBefore: Int = 0,
    val travelAfter: Int = 0,
    val tags: List<String> = emptyList(),
) {
    /** A tag's usual length, while the event still lasts the hour a new one does. */
    fun lasting(minutes: Long?): EventDraft =
        if (minutes == null || allDay || end != start.plusHours(1)) this else copy(end = start.plusMinutes(minutes))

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
        // "#school" typed in the name is a tag of the event too.
        val (name, typed) = takeTags(title)
        return NewEvent(name, span, allDay, location.trim(), repeat,
            if (allDay) 0 else travelBefore, if (allDay) 0 else travelAfter, busy ?: !allDay,
            cleanTags(tags + typed))
    }

    companion object {
        /** The next whole hour, for an hour. */
        fun at(now: LocalDateTime): EventDraft =
            now.truncatedTo(ChronoUnit.HOURS).plusHours(1).let { EventDraft(it, it.plusHours(1)) }

        /** The time picked on the calendar. */
        fun over(span: TimeSpan, zone: ZoneId): EventDraft =
            EventDraft(LocalDateTime.ofInstant(span.start, zone), LocalDateTime.ofInstant(span.end, zone))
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
        SwitchRow("Busy", draft.busy ?: !draft.allDay) { onChange(draft.copy(busy = it)) }
        if (!draft.allDay) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            fun minutes(text: String) = (text.filter(Char::isDigit).take(4).toIntOrNull() ?: 0).coerceIn(0, MAX_TRAVEL)
            OutlinedTextField(draft.travelBefore.takeIf { it > 0 }?.toString().orEmpty(),
                { onChange(draft.copy(travelBefore = minutes(it))) }, label = { Text("Travel before") },
                singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(draft.travelAfter.takeIf { it > 0 }?.toString().orEmpty(),
                { onChange(draft.copy(travelAfter = minutes(it))) }, label = { Text("Travel after") },
                singleLine = true, modifier = Modifier.weight(1f))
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

@Composable
internal fun EventTagChips(draft: EventDraft, onChange: (EventDraft) -> Unit) {
    val known = LocalTags.current
    TagChips(draft.tags, known.map { it.name }) { name, on ->
        val tags = if (on) (draft.tags + name).distinct() else draft.tags - name
        onChange(draft.copy(tags = tags).lasting(tagMinutes(tags, known)))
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
    extra: List<Pair<String, () -> Unit>> = emptyList(),
) {
    var open by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, Modifier.semantics { contentDescription = "More actions" }) { Text("\u22EE") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            extra.forEach { (label, act) -> DropdownMenuItem(text = { Text(label) }, onClick = { open = false; act() }) }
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
        // Several times in some days is always counted from done, and opens by its count.
        if (rule.times > 1) {
            Text(habitSentence(rule, start, dated), style = MaterialTheme.typography.bodySmall)
            return@Column
        }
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

/** Lets the panel ask before typed changes are thrown away. The editor inside says whether there are any. */
class CloseGuard(private val close: () -> Unit) {
    var dirty = false
    var asking by mutableStateOf(false)
    fun request() {
        if (dirty) asking = true else close()
    }
}

val LocalCloseGuard = staticCompositionLocalOf<CloseGuard?> { null }

/** Whether the window has room for the editor in two columns. */
val LocalPanelWide = staticCompositionLocalOf { false }

@Composable
private fun DiscardDialog(onDiscard: () -> Unit, onKeep: () -> Unit) = AlertDialog(
    onDismissRequest = onKeep,
    title = { Text("Discard changes?") },
    text = { Text("What you changed has not been saved.") },
    confirmButton = { TextButton(onClick = onDiscard) { Text("Discard") } },
    dismissButton = { TextButton(onClick = onKeep) { Text("Keep editing") } },
)

/** The phone's panel: a drawer from the bottom. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskDrawer(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val latest by rememberUpdatedState(onDismiss)
    val guard = remember { CloseGuard { latest() } }
    val scope = rememberCoroutineScope()
    // A swipe or a tap outside must not drop what was typed.
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { value ->
        (value != SheetValue.Hidden || !guard.dirty).also { if (!it) guard.asking = true }
    })
    ModalBottomSheet(onDismissRequest = guard::request, sheetState = sheet) {
        CompositionLocalProvider(LocalCloseGuard provides guard) { content() }
        if (guard.asking) DiscardDialog(onDiscard = { guard.asking = false; latest() }) {
            guard.asking = false
            // The back key hides the sheet before it asks.
            scope.launch { sheet.show() }
        }
    }
}

/** The computer's panel: over whatever is open, moved by its top edge. 340 wide, or twice that for
 * two columns in a wide window. */
@Composable
fun FloatingPanel(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val latest by rememberUpdatedState(onDismiss)
    val guard = remember { CloseGuard { latest() } }
    val wide = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } >= 900.dp
    Dialog(onDismissRequest = guard::request, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var moved by remember { mutableStateOf(Offset.Zero) }
        Surface(
            Modifier.offset { IntOffset(moved.x.roundToInt(), moved.y.roundToInt()) }.width(if (wide) 680.dp else 340.dp).padding(vertical = 24.dp),
            shape = MaterialTheme.shapes.large, shadowElevation = 8.dp,
        ) {
            Column {
                // No handle drawn, which reads as a phone's drawer; the top edge still moves it.
                Box(Modifier.fillMaxWidth().height(16.dp).pointerInput(Unit) {
                    detectDragGestures { change, by -> change.consume(); moved += by }
                })
                CompositionLocalProvider(LocalCloseGuard provides guard, LocalPanelWide provides wide) { content() }
            }
        }
        if (guard.asking) DiscardDialog(onDiscard = { guard.asking = false; latest() }) { guard.asking = false }
    }
}

/** An event made from what a task form holds: its tags, and a tag's usual length. */
fun EventDraft.tagged(chosen: List<String>, known: List<TagInfo>): EventDraft {
    val all = (tags + chosen).distinct()
    return copy(tags = all).lasting(tagMinutes(all, known))
}

/** What else a new event can take, each behind its icon. */
@Composable
fun EventExtras(
    key: String?, draft: EventDraft, onDraft: (EventDraft) -> Unit, location: String, onLocation: (String) -> Unit,
    budget: String, onBudget: (String) -> Unit,
) {
    val sections = listOfNotNull(
        FormSection("tags", "Tags", FormIcons.Tag, draft.tags.isNotEmpty()),
        FormSection("place", "Location", FormIcons.Place, location.isNotEmpty()),
        FormSection("money", "Budget", FormIcons.Money, budget.isNotEmpty()).takeIf { LocalCosts.current != null },
    )
    val open = rememberOpenSections(key, sections)
    SectionBar(sections, open)
    val shown = sections.filter(open::shows).map { it.key }
    if ("tags" in shown) FormCard { EventTagChips(draft, onDraft) }
    if ("place" in shown) FormCard {
        OutlinedTextField(location, onLocation, label = { Text("Location") }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
    }
    if ("money" in shown) FormCard {
        OutlinedTextField(budget, { onBudget(it.filter(Char::isDigit).take(7)) }, singleLine = true,
            prefix = { Text("$") }, label = { Text("Budget") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
    }
}
