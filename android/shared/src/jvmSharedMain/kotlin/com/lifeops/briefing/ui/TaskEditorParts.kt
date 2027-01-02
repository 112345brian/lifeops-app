package com.lifeops.briefing.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lifeops.briefing.TASK_COLOURS
import com.lifeops.briefing.calendar.CalCalendar
import com.lifeops.briefing.calendar.MAX_TRAVEL
import com.lifeops.briefing.calendar.NewEvent
import com.lifeops.briefing.calendar.Repeat
import com.lifeops.briefing.calendar.allDaySpan
import com.lifeops.briefing.colourArgb
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.durationWords
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.tags.TagInfo
import com.lifeops.briefing.tags.cleanTags
import com.lifeops.briefing.tags.tagMinutes
import com.lifeops.briefing.tasks.takeTags
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/* Pieces of the item panel that the phone and the computer draw alike. */

/** Where the form can put an event. [add] says whether it was taken. */
class EventSink(val calendars: List<CalCalendar>, val add: (calendarId: Long, event: NewEvent) -> Boolean)

/** The Event/Task choice: two words, the chosen one filled. */
@Composable
fun KindSwitch(event: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.padding(start = EDITOR_INDENT), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf("Event" to true, "Task" to false).forEach { (label, value) ->
            val on = event == value
            Box(
                Modifier.heightIn(min = 48.dp).widthIn(min = 56.dp)
                    .selectable(selected = on, role = Role.Tab, onClick = { onChange(value) }),
                contentAlignment = Alignment.Center,
            ) {
                Surface(shape = MaterialTheme.shapes.medium,
                    color = if (on) MaterialTheme.colorScheme.surfaceContainerHighest else Color.Transparent) {
                    Text(label, Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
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

/** An event's cards: its calendar, when it is, and how long it takes to get there. [dial] picks
 * times on a clock face; without it they are typed. */
@Composable
fun EventFields(draft: EventDraft, calendars: List<CalCalendar>, dial: Boolean, onChange: (EventDraft) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    var repeating by remember { mutableStateOf(false) }
    val chosen = calendars.find { it.id == draft.calendarId } ?: calendars.first()
    SettingCard(FormIcons.Calendar) {
        Box {
            CardHeader(chosen.name, choosing, Modifier.semantics { contentDescription = "Calendar" }) { choosing = true }
            EditorMenu(choosing, { choosing = false }) {
                calendars.forEach {
                    MenuChoice(it.name, it.id == chosen.id) { choosing = false; onChange(draft.copy(calendarId = it.id)) }
                }
            }
        }
    }
    SettingCard(FormIcons.Clock) {
        SwitchRow("All day", draft.allDay) { onChange(draft.copy(allDay = it)) }
        // A new start keeps the length.
        fun move(to: LocalDateTime) = onChange(draft.copy(start = to, end = to.plus(Duration.between(draft.start, draft.end))))
        SentenceRow("Starts") {
            DateValue(draft.start.toLocalDate(), "Date") { move(it.atTime(draft.start.toLocalTime())) }
            if (!draft.allDay) TimeValue(draft.start.toLocalTime(), dial) { move(draft.start.toLocalDate().atTime(it)) }
        }
        SentenceRow("Ends") {
            DateValue(draft.end.toLocalDate(), "Date") { onChange(draft.copy(end = it.atTime(draft.end.toLocalTime()))) }
            if (!draft.allDay) TimeValue(draft.end.toLocalTime(), dial) { onChange(draft.copy(end = draft.end.toLocalDate().atTime(it))) }
        }
        SentenceRow("Repeat") {
            Box {
                ValueButton(draft.repeat.label) { repeating = true }
                EditorMenu(repeating, { repeating = false }) {
                    Repeat.entries.forEach {
                        MenuChoice(it.label, it == draft.repeat) { repeating = false; onChange(draft.copy(repeat = it)) }
                    }
                }
            }
        }
        SwitchRow("Busy", draft.busy ?: !draft.allDay) { onChange(draft.copy(busy = it)) }
    }
    if (!draft.allDay) SettingCard(FormIcons.Travel) {
        Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            fun minutes(text: String) = (text.filter(Char::isDigit).take(4).toIntOrNull() ?: 0).coerceIn(0, MAX_TRAVEL)
            OutlinedTextField(draft.travelBefore.takeIf { it > 0 }?.toString().orEmpty(),
                { onChange(draft.copy(travelBefore = minutes(it))) }, label = { Text("Travel before") },
                singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(draft.travelAfter.takeIf { it > 0 }?.toString().orEmpty(),
                { onChange(draft.copy(travelAfter = minutes(it))) }, label = { Text("Travel after") },
                singleLine = true, modifier = Modifier.weight(1f))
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
        IconButton(onClick = { open = true }) { Icon(FormIcons.MoreHoriz, contentDescription = "More actions") }
        EditorMenu(open, { open = false }) {
            extra.forEach { (label, act) -> MenuChoice(label) { open = false; act() } }
            MenuChoice("Duplicate") { open = false; onDuplicate() }
            if (autoIgnore != null) MenuChoice(if (autoIgnore) "Turn auto-ignore off" else "Turn auto-ignore on") {
                open = false; onAutoIgnore(!autoIgnore)
            }
            if (onConvert != null) MenuChoice("Convert to event") { open = false; onConvert() }
            MenuChoice("Delete task") { open = false; confirming = true }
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
        Switch(checked = checked, onCheckedChange = null, colors = SwitchDefaults.colors(checkedThumbColor = Color.White))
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
    EditorTheme {
        ModalBottomSheet(onDismissRequest = guard::request, sheetState = sheet) {
            CompositionLocalProvider(LocalCloseGuard provides guard) { content() }
            if (guard.asking) DiscardDialog(onDiscard = { guard.asking = false; latest() }) {
                guard.asking = false
                // The back key hides the sheet before it asks.
                scope.launch { sheet.show() }
            }
        }
    }
}

/** The computer's panel: over whatever is open, moved by its top edge. 380 wide, which keeps the notes' buttons on one line, or twice that when
 * the form has a second column to show in a wide window. */
@Composable
fun FloatingPanel(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val latest by rememberUpdatedState(onDismiss)
    val guard = remember { CloseGuard { latest() } }
    val wide = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } >= 900.dp
    val second = remember { mutableStateOf(false) }
    EditorTheme {
        Dialog(onDismissRequest = guard::request, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            var moved by remember { mutableStateOf(Offset.Zero) }
            Surface(
                Modifier.offset { IntOffset(moved.x.roundToInt(), moved.y.roundToInt()) }
                    .width(if (wide && second.value) 760.dp else 380.dp).padding(vertical = 24.dp),
                shape = RoundedCornerShape(14.dp), shadowElevation = 8.dp,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column {
                    // No handle drawn, which reads as a phone's drawer; the top edge still moves it.
                    Box(Modifier.fillMaxWidth().height(12.dp).pointerInput(Unit) {
                        detectDragGestures { change, by -> change.consume(); moved += by }
                    })
                    CompositionLocalProvider(LocalCloseGuard provides guard, LocalPanelWide provides wide,
                        LocalSecondColumn provides second) { content() }
                }
            }
            if (guard.asking) DiscardDialog(onDiscard = { guard.asking = false; latest() }) { guard.asking = false }
        }
    }
}

/** Where a form in the panel says it has a second column, so the panel widens for it. */
val LocalSecondColumn = staticCompositionLocalOf<MutableState<Boolean>?> { null }

/** An event made from what a task form holds: its tags, and a tag's usual length. */
fun EventDraft.tagged(chosen: List<String>, known: List<TagInfo>): EventDraft {
    val all = (tags + chosen).distinct()
    return copy(tags = all).lasting(tagMinutes(all, known))
}

/** What else a new event can take, a card each. */
@Composable
fun EventExtras(
    draft: EventDraft, onDraft: (EventDraft) -> Unit, location: String, onLocation: (String) -> Unit,
    budget: String, onBudget: (String) -> Unit,
) {
    TagsCard(draft.tags) { EventTagChips(draft, onDraft) }
    LocationCard(location, onLocation)
    if (LocalCosts.current != null) SettingCard(FormIcons.Money) {
        PlainField(budget, { onBudget(it.filter(Char::isDigit).take(7)) }, "Budget", prefix = "$",
            keyboard = KeyboardOptions(keyboardType = KeyboardType.Number))
    }
}

/* The editor's look: filled cards, each behind its icon, under a header that closes and saves. */

/** How far the title and the Event/Task choice stand in, to line up with the words in the cards. */
val EDITOR_INDENT = 32.dp

/** The app's theme, made compact and accented in blue for the editor, its menus and its pickers.
 * Applying it twice changes nothing. */
@Composable
fun EditorTheme(content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    // Blue in both themes, where the app's own primary is yellow or charcoal.
    val accent = colors.secondary
    val filled = lerp(colors.surfaceContainerHigh, accent, 0.22f)
    MaterialTheme(
        colorScheme = colors.copy(
            primary = accent, onPrimary = colors.onSecondary,
            primaryContainer = filled, onPrimaryContainer = colors.onSurface,
            secondaryContainer = filled, onSecondaryContainer = colors.onSurface,
            tertiary = accent, onTertiary = colors.onSecondary,
            tertiaryContainer = filled, onTertiaryContainer = colors.onSurface,
        ),
        typography = type.copy(
            headlineSmall = type.bodyLarge.copy(fontSize = 22.sp, lineHeight = 29.sp, fontWeight = FontWeight.SemiBold),
            bodyLarge = type.bodyLarge.copy(fontSize = 15.sp, lineHeight = 21.sp),
        ),
        shapes = Shapes(extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(8.dp),
            medium = RoundedCornerShape(8.dp), large = RoundedCornerShape(14.dp), extraLarge = RoundedCornerShape(16.dp)),
        content = content,
    )
}

/** Close on the left and what saves on the right. A saved task says how it stands between them, and
 * has its menu at the end. */
@Composable
fun EditorHeader(
    onClose: (() -> Unit)?, label: String, enabled: Boolean, onAnother: (() -> Unit)?, onSave: () -> Unit,
    state: String? = null, menu: (@Composable () -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (onClose != null) CloseButton(onClose)
        Box(Modifier.weight(1f)) { state?.let { StatusPill(it) } }
        if (onAnother != null) IconButton(onClick = onAnother, enabled = enabled) {
            Icon(Icons.Default.Add, contentDescription = "Save and add another")
        }
        Button(onClick = onSave, enabled = enabled, shape = MaterialTheme.shapes.medium,
            contentPadding = PaddingValues(horizontal = 20.dp)) { Text(label) }
        menu?.invoke()
    }
}

/** The name, large, over a line that starts where the words in the cards do. A saved task's circle
 * stands before it ([leading]), its name wraps, and a finished one is struck through. */
@Composable
fun EditorTitle(
    value: String, onChange: (String) -> Unit, name: String, focus: FocusRequester, onDone: () -> Unit,
    trailing: (@Composable () -> Unit)?, struck: Boolean = false, leading: (@Composable () -> Unit)? = null,
) {
    val saved = leading != null
    val colors = MaterialTheme.colorScheme
    val large = MaterialTheme.typography.headlineSmall.copy(color = colors.onSurface)
    val style = if (!struck) large else large.copy(textDecoration = TextDecoration.LineThrough,
        color = colors.onSurfaceVariant)
    // The card's edge and padding, then its icon.
    val indent = EDITOR_INDENT + 11.dp
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (leading == null) Spacer(Modifier.width(indent))
        else Box(Modifier.widthIn(min = indent)) { leading() }
        BasicTextField(
            value, { onChange(it.replace('\n', ' ')) }, textStyle = style, singleLine = !saved, maxLines = 4,
            cursorBrush = SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onDone() }),
            modifier = Modifier.weight(1f).padding(end = 11.dp).focusRequester(focus)
                .semantics { contentDescription = name }
                // A name that wraps still saves on Enter.
                .onPreviewKeyEvent {
                    val enter = saved && it.key == Key.Enter
                    if (enter && it.type == KeyEventType.KeyDown) onDone()
                    enter
                },
            decorationBox = { field ->
                Row(
                    Modifier.heightIn(min = 48.dp).drawBehind {
                        if (!saved) drawLine(colors.primary, Offset(0f, size.height), Offset(size.width, size.height),
                            strokeWidth = 2.dp.toPx())
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f).padding(vertical = 6.dp)) {
                        if (value.isEmpty()) Text("Add title", style = large, color = colors.onSurfaceVariant)
                        field()
                    }
                    trailing?.invoke()
                }
            },
        )
    }
}

/** One group of fields. */
@Composable
fun FormCard(content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = if (colors.surface.luminance() < 0.5f) colors.surfaceContainerHigh else colors.surfaceContainerLowest,
        shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp), content = content)
    }
}

/** A card behind its icon, which stays beside the first line. */
@Composable
fun SettingCard(icon: ImageVector, content: @Composable ColumnScope.() -> Unit) {
    FormCard {
        Row(Modifier.fillMaxWidth()) {
            CardIcon(icon)
            Column(Modifier.weight(1f), content = content)
        }
    }
}

@Composable
private fun CardIcon(icon: ImageVector) {
    Box(Modifier.width(EDITOR_INDENT).height(48.dp), contentAlignment = Alignment.CenterStart) {
        Icon(icon, contentDescription = null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A card's one line that opens something, with the arrow that says so. */
@Composable
fun CardHeader(text: String, open: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f))
        Icon(if (open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, contentDescription = null)
    }
}

/** The tags, named on one line that opens the chips. */
@Composable
fun TagsCard(tags: List<String>, chips: @Composable () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    SettingCard(FormIcons.Tag) {
        CardHeader(if (tags.isEmpty()) "Tags" else tags.joinToString(", "), open) { open = !open }
        if (open) chips()
    }
}

/** A field with nothing drawn round it: the card is its box. */
@Composable
fun PlainField(
    value: String, onChange: (String) -> Unit, name: String, placeholder: String = name,
    prefix: String? = null, keyboard: KeyboardOptions = KeyboardOptions.Default,
) {
    val style = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface)
    BasicTextField(
        value, onChange, Modifier.fillMaxWidth().semantics { contentDescription = name },
        textStyle = style, singleLine = true, keyboardOptions = keyboard,
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        decorationBox = { field ->
            FieldBox(value.isEmpty(), placeholder, prefix?.takeIf { value.isNotEmpty() }, field)
        },
    )
}

@Composable
private fun FieldBox(empty: Boolean, placeholder: String, prefix: String?, field: @Composable () -> Unit) {
    Row(Modifier.heightIn(min = 48.dp).padding(vertical = 13.dp)) {
        prefix?.let { Text(it) }
        Box(Modifier.weight(1f)) {
            if (empty) Text(placeholder, color = MaterialTheme.colorScheme.onSurfaceVariant)
            field()
        }
    }
}

/** The notes, under the buttons that mark them up. They are stored as the Markdown typed. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NotesCard(notes: String, onChange: (String) -> Unit) {
    var held by remember { mutableStateOf(TextFieldValue(notes)) }
    val field = if (held.text == notes) held else TextFieldValue(notes, TextRange(notes.length))
    fun change(next: TextFieldValue) {
        held = next
        if (next.text != notes) onChange(next.text)
    }
    FormCard {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // The icon gives up its place where it would push a button to a second line.
            val icon = maxWidth >= EDITOR_INDENT + 48.dp * NoteFormat.entries.size
            Row(Modifier.fillMaxWidth()) {
                if (icon) CardIcon(FormIcons.Notes)
                FlowRow(Modifier.weight(1f)) { NoteButtons(field, ::change) }
            }
        }
        val style = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface)
        BasicTextField(
            field, ::change, Modifier.fillMaxWidth().padding(start = EDITOR_INDENT, end = 8.dp).semantics { contentDescription = "Notes" },
            textStyle = style, minLines = 3, maxLines = 12, cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            decorationBox = { inner -> FieldBox(field.text.isEmpty(), "Add notes", null, inner) },
        )
    }
}

@Composable
private fun NoteButtons(field: TextFieldValue, change: (TextFieldValue) -> Unit) {
    NoteFormat.entries.forEach { format ->
        IconButton(onClick = {
            val done = formatNotes(field.text, field.selection.start, field.selection.end, format)
            change(TextFieldValue(done.text, TextRange(done.start, done.end)))
        }, modifier = Modifier.semantics { contentDescription = format.label }) {
            val icon = format.icon
            if (icon != null) Icon(icon, contentDescription = null, Modifier.size(20.dp))
            else Text(format.mark, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                fontStyle = if (format == NoteFormat.ITALIC) FontStyle.Italic else null,
                textDecoration = if (format == NoteFormat.STRIKE) TextDecoration.LineThrough else null)
        }
    }
}

@Composable
fun LocationCard(location: String, onChange: (String) -> Unit) {
    SettingCard(FormIcons.Place) { PlainField(location, onChange, "Location") }
}

/** A task's own colour; without one its tags and dates colour it. */
@Composable
fun ColourCard(colour: String?, onPick: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val name = TASK_COLOURS.firstOrNull { it.second.equals(colour, ignoreCase = true) }?.first ?: colour ?: "Automatic"
    SettingCard(FormIcons.Palette) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { open = true },
            verticalAlignment = Alignment.CenterVertically) {
            Text("Colour", Modifier.weight(1f))
            Box {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    colourArgb(colour)?.let { Box(Modifier.size(12.dp).background(Color(it), CircleShape)) }
                    Text(name, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                EditorMenu(open, { open = false }) {
                    (listOf("Automatic" to null) + TASK_COLOURS).forEach { (label, hex) ->
                        MenuChoice(label, hex.equals(colour, ignoreCase = true), colourArgb(hex)) { open = false; onPick(hex) }
                    }
                }
            }
        }
    }
}

/** A menu of the editor's choices. */
@Composable
fun EditorMenu(open: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(
        open, onDismissRequest = onDismiss, shape = RoundedCornerShape(12.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)), content = content,
    )
}

/** One line of [EditorMenu]; the chosen one is filled. */
@Composable
fun MenuChoice(label: String, chosen: Boolean = false, dot: Long? = null, onClick: () -> Unit) {
    val shade = if (chosen) MaterialTheme.colorScheme.surfaceContainerHighest else Color.Transparent
    DropdownMenuItem(
        text = { Text(label) }, onClick = onClick,
        leadingIcon = dot?.let { { Box(Modifier.size(12.dp).background(Color(it), CircleShape)) } },
        modifier = Modifier.padding(horizontal = 6.dp).clip(RoundedCornerShape(8.dp)).background(shade),
    )
}

/** "I need" and its value, reading on from left to right. A value too wide goes on to the next line. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SentenceRow(label: String, value: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.padding(end = 4.dp))
        FlowRow(Modifier.weight(1f)) { value() }
    }
}

/** A setting's name, with what it is set to at the end of the line. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FieldRow(label: String, value: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        // The label is measured first, so wide values wrap beside it instead of squeezing it.
        Text(label, Modifier.padding(end = 12.dp))
        // A value too wide for one line, with a large font, goes on to the next.
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.End) { value() }
    }
}

/** A value that is tapped to change it, in the accent; [dotted] for a date or a time. */
@Composable
fun ValueButton(text: String, dotted: Boolean = false, onClick: () -> Unit) {
    val colour = MaterialTheme.colorScheme.primary
    // Not a TextButton, which centres a short value in a wide button and breaks the sentence.
    Box(Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(MaterialTheme.shapes.medium)
        .clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.CenterStart) {
        Text(text, Modifier.padding(horizontal = 4.dp).then(if (!dotted) Modifier else Modifier.drawBehind {
            val dash = 2.dp.toPx()
            drawLine(colour.copy(alpha = 0.7f), Offset(0f, size.height), Offset(size.width, size.height),
                strokeWidth = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash)))
        }), color = colour)
    }
}

/** A value that opens its choices. */
@Composable
fun <T> ValuePick(shown: String, options: List<Pair<T, String>>, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        ValueButton(shown) { open = true }
        EditorMenu(open, { open = false }) {
            options.forEach { (value, label) -> MenuChoice(label, label == shown) { open = false; onPick(value) } }
        }
    }
}

/** A date, opening a calendar. [clear] is the calendar's button that takes the date away. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateValue(
    value: LocalDate?, empty: String, clear: Pair<String, () -> Unit>? = null,
    /** Held by the caller when something besides the date opens the calendar too. */
    opened: MutableState<Boolean> = remember { mutableStateOf(false) },
    onPick: (LocalDate) -> Unit,
) {
    var open by opened
    ValueButton(value?.format(DateTimeFormatter.ofPattern("EEE, MMM d")) ?: empty, dotted = true) { open = true }
    if (!open) return
    // The picker works in UTC midnights, so convert both ways in UTC.
    val state = rememberDatePickerState((value ?: LocalDate.now()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    val colors = DatePickerDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
    DatePickerDialog(
        onDismissRequest = { open = false },
        confirmButton = {
            TextButton(onClick = {
                state.selectedDateMillis?.let { onPick(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                open = false
            }) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } },
        shape = MaterialTheme.shapes.extraLarge, colors = colors,
    ) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            DatePicker(state, title = null, colors = colors, headline = {
                // Small, where Material's own would shout the date over the editor.
                val chosen = state.selectedDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                Text(chosen?.format(DateTimeFormatter.ofPattern("MMM d, yyyy")).orEmpty(),
                    Modifier.padding(start = 24.dp, bottom = 12.dp), style = MaterialTheme.typography.titleMedium)
            })
            if (clear != null && value != null) {
                OutlinedButton(onClick = { open = false; clear.second() }, shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).heightIn(min = 48.dp)) {
                    Icon(Icons.Default.Close, contentDescription = null, Modifier.size(18.dp))
                    Text(clear.first, Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

/** A time: on a clock face with [dial], typed without it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeValue(value: LocalTime?, dial: Boolean, onPick: (LocalTime) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ValueButton(value?.format(DateTimeFormatter.ofPattern("h:mm a")) ?: "Time", dotted = true) { open = true }
    if (!open) return
    val state = rememberTimePickerState(value?.hour ?: 17, value?.minute ?: 0)
    AlertDialog(
        onDismissRequest = { open = false },
        confirmButton = {
            TextButton(onClick = { onPick(LocalTime.of(state.hour, state.minute)); open = false }) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        text = {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                val colors = TimePickerDefaults.colors(clockDialColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    timeSelectorUnselectedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest)
                if (dial) TimePicker(state, colors = colors) else TimeInput(state, colors = colors)
            }
        },
    )
}

/** "I need … / during … / priority / Due by …", and when it can be started. [onMore] is the way to
 * the rest, at its foot; null where the rest is already shown. */
@Composable
fun SentenceCard(
    /** A task that is not auto-scheduled has no length or hours to ask for. */
    auto: Boolean,
    duration: String, durationRead: Boolean, onDuration: () -> Unit, spark: (() -> Unit)?,
    /** Where a learned length came from. */
    why: String?,
    sets: HourSets, hours: String, onHours: (String) -> Unit,
    priority: Int, priorityRead: Boolean, onPriority: (Int) -> Unit,
    due: LocalDateTime?, dueRead: Boolean, onDue: (LocalDateTime?) -> Unit, dial: Boolean,
    started: (@Composable () -> Unit)?,
    more: Boolean, onMore: (() -> Unit)?,
) {
    SettingCard(FormIcons.Clock) {
        if (auto) {
            SentenceRow("I need") {
                ReadTint(durationRead) { ValueButton(duration, onClick = onDuration) }
                spark?.let { AskTotal(it) }
            }
            why?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            SentenceRow("during") {
                val (options, selected) = hourOptions(sets, hours)
                ValuePick(options[selected].second, options, onHours)
            }
        }
        PriorityRow(priority, priorityRead, onPriority)
        SentenceRow("Due by") {
            ReadTint(dueRead) {
                DateValue(due?.toLocalDate(), "No deadline", "Clear deadline" to { onDue(null) }) {
                    onDue(it.atTime(due?.toLocalTime() ?: LocalTime.of(17, 0)))
                }
                TimeValue(due?.toLocalTime(), dial) { onDue((due?.toLocalDate() ?: LocalDate.now()).atTime(it)) }
            }
        }
        started?.let {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            it()
        }
        if (onMore != null) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            TextButton(onClick = onMore, modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant)) {
                Text("More options")
                Icon(if (more) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, contentDescription = null)
            }
        }
    }
}

/** The priority under its flag, which takes a colour above Normal. */
@Composable
private fun PriorityRow(priority: Int, read: Boolean, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    val colour = when {
        priority >= 2 -> colors.error
        priority == 1 -> if (dark) Signboard.Yellow else Color(0xFF7A5C00)
        else -> colors.onSurfaceVariant
    }
    Box {
        ReadTint(read) {
            Row(Modifier.heightIn(min = 48.dp).clickable { open = true }, verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(FormIcons.Flag, contentDescription = null, Modifier.size(16.dp), tint = colour)
                Text("${PRIORITIES.firstOrNull { it.first == priority }?.second ?: "Normal"} priority", color = colour)
            }
        }
        EditorMenu(open, { open = false }) {
            PRIORITIES.forEach { (value, label) -> MenuChoice(label, value == priority) { open = false; onPick(value) } }
        }
    }
}

/** When it can be started: [shown] is null for now. */
@Composable
fun StartRow(
    shown: LocalDateTime?, read: Boolean, dial: Boolean,
    onDate: (LocalDate) -> Unit, onTime: (LocalTime) -> Unit, onClear: () -> Unit,
) {
    val open = remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            SentenceRow("Can be started") {
                ReadTint(read) {
                    DateValue(shown?.toLocalDate(), "Now", "Start now" to onClear, open, onDate)
                    if (shown != null) TimeValue(shown.toLocalTime(), dial, onTime)
                }
            }
        }
        IconButton(onClick = { open.value = true }) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Change when it can be started")
        }
    }
}

/** Whether the work can be done in parts, and the shortest of them. [block] is 0 when it cannot. */
@Composable
fun SplitCard(block: Long, onToggle: (Boolean) -> Unit, onPick: (Long) -> Unit) {
    SettingCard(FormIcons.Split) {
        SwitchRow("Splittable", block != 0L, onToggle)
        if (block != 0L) FieldRow("Min duration") {
            ValuePick(durationWords(block * 60_000), BLOCK_PRESETS.map { it to durationWords(it * 60_000) }, onPick)
        }
    }
}

/** The time kept free on each side. [own] are the task's stored lengths, which stay on offer. */
@Composable
fun BufferCard(before: Int, after: Int, own: Pair<Int?, Int?>, onBefore: (Int) -> Unit, onAfter: (Int) -> Unit) {
    SettingCard(FormIcons.Travel) {
        BufferRow("Buffer before", before, own.first, onBefore)
        BufferRow("Buffer after", after, own.second, onAfter)
    }
}

@Composable
private fun BufferRow(label: String, value: Int, own: Int?, onPick: (Int) -> Unit) {
    fun words(minutes: Int) = if (minutes == 0) "None" else durationWords(minutes * 60_000L)
    // An imported length outside the usual ones can be picked again.
    val choices = (listOf(0, 5, 15, 30, 60) + listOfNotNull(own, value)).distinct().sorted()
    FieldRow(label) {
        ValuePick(words(value), choices.map { it to words(it) }, onPick)
        if (value != 0) IconButton(onClick = { onPick(0) }) {
            Icon(Icons.Default.Close, contentDescription = "Clear ${label.lowercase()}", Modifier.size(18.dp))
        }
    }
}
