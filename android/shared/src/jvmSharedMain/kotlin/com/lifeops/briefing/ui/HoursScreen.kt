package com.lifeops.briefing.ui

import com.lifeops.briefing.scheduling.estimateChange
import com.lifeops.briefing.scheduling.Prefer
import com.lifeops.briefing.scheduling.preferChange
import com.lifeops.briefing.scheduling.lockChange
import com.lifeops.briefing.scheduling.bufferChange
import com.lifeops.briefing.scheduling.bufferDaysChange
import com.lifeops.briefing.scheduling.MAX_BUFFER_DAYS
import com.lifeops.briefing.scheduling.timesText
import com.lifeops.briefing.scheduling.clockText
import androidx.compose.material3.Surface
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.runtime.MutableState
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.lifeops.briefing.scheduling.DAY_MINUTES
import com.lifeops.briefing.scheduling.pruned
import com.lifeops.briefing.scheduling.unsaved
import com.lifeops.briefing.scheduling.untilMinute
import com.lifeops.briefing.scheduling.withDraft
import com.lifeops.briefing.scheduling.withoutSet
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.scheduling.DailyHours
import com.lifeops.briefing.scheduling.HourSet
import com.lifeops.briefing.scheduling.HoursPreview
import com.lifeops.briefing.scheduling.Limit
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.dailyHours
import com.lifeops.briefing.scheduling.dateChange
import com.lifeops.briefing.scheduling.daysChange
import com.lifeops.briefing.scheduling.daysOffChanges
import com.lifeops.briefing.scheduling.defaultChange
import com.lifeops.briefing.scheduling.deleteChange
import com.lifeops.briefing.scheduling.maxChanges
import com.lifeops.briefing.scheduling.nameProblem
import com.lifeops.briefing.scheduling.newSetChange
import com.lifeops.briefing.scheduling.nextRange
import com.lifeops.briefing.scheduling.pickedScript
import com.lifeops.briefing.scheduling.rangesText
import com.lifeops.briefing.scheduling.scriptChange
import com.lifeops.briefing.scheduling.summary
import com.lifeops.briefing.scheduling.upcomingDates
import com.lifeops.briefing.scheduling.uses
import com.lifeops.briefing.scheduling.words
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import java.util.UUID

/** The platform's "Script" button: it opens the system file picker and hands
 * back the file's name and bytes, or null bytes where it could not be read. */
typealias ScriptPicker = @Composable (onPicked: (name: String, bytes: ByteArray?) -> Unit) -> Unit

/**
 * Scheduling hours: the named sets, which one is the default and each list's,
 * the daily maximum and days off. [open] is the set being edited. [hours] has
 * its sets counted in; [onChange] takes the keys to write. [tasks] and
 * [routines] are titles with their stored hours, to say what a set is used by.
 *
 * A set's name, week and dates are kept in [draft], as keys to write, until Save.
 * A host that holds it keeps the changes when the screen is left.
 */
@Composable
fun HoursScreen(
    hours: WorkHours,
    tasks: List<Pair<String, String?>>,
    routines: List<Pair<String, String?>>,
    today: LocalDate,
    open: String?,
    onOpen: (String?) -> Unit,
    onChange: (Map<String, String>) -> Unit,
    pickScript: ScriptPicker,
    /** A limit to scroll to. */
    show: Limit? = null,
    draft: MutableState<Map<String, String>> = remember { mutableStateOf(emptyMap()) },
) {
    // Unfolded and on the computer there is room for the list and a set side by side.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 640.dp
        val set = hours.sets.byId(open) ?: if (wide) hours.sets.byId(hours.sets.defaultId) ?: hours.sets.sets.firstOrNull()
        else null
        @Composable
        fun page(set: HourSet) = key(set.id) {
            SetPage(set, hours, today, { hours.sets.uses(set.id, tasks, routines) }, onOpen, onChange, pickScript,
                draft, back = !wide)
        }
        when {
            wide -> Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.width(300.dp)) { SetList(hours, today, set?.id, draft.value, onOpen, onChange, show) }
                Column(Modifier.weight(1f)) { set?.let { page(it) } }
            }
            set != null -> page(set)
            else -> SetList(hours, today, null, draft.value, onOpen, onChange, show)
        }
    }
}

@Composable
private fun Heading(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier.padding(top = 16.dp, bottom = 6.dp), style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** One group of related rows. */
@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), content = content)
    }
}

/** Adds something; outlined, so it does not read as a row or as removing. */
@Composable
private fun Add(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.padding(top = 4.dp)) { Text(label) }
}

/** Takes something away; red, and always confirmed. */
@Composable
private fun Remove(onClick: () -> Unit) {
    TextButton(onClick = onClick) { Text("Remove", color = MaterialTheme.colorScheme.error) }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun SetList(
    hours: WorkHours,
    today: LocalDate,
    selected: String?,
    draft: Map<String, String>,
    onOpen: (String?) -> Unit,
    onChange: (Map<String, String>) -> Unit,
    show: Limit?,
) {
    val sets = hours.sets
    var naming by remember { mutableStateOf(false) }
    val max = remember { BringIntoViewRequester() }
    val off = remember { BringIntoViewRequester() }
    LaunchedEffect(show) {
        if (show == Limit.DailyMax) max.bringIntoView()
        if (show == Limit.DayOff) off.bringIntoView()
    }
    Column(Modifier.fillMaxWidth()) {
        if (sets.sets.isNotEmpty()) Panel {
            sets.sets.forEachIndexed { index, set ->
                if (index > 0) HorizontalDivider()
                Row(Modifier.fillMaxWidth().clickable { onOpen(set.id) }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(set.name, style = MaterialTheme.typography.titleSmall,
                            color = if (set.id == selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface)
                        Text(set.summary(), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (set.unsaved(draft).isNotEmpty()) Text("Unsaved", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary)
                    }
                    Text("›", style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Add("+ New") { naming = true }

        if (sets.sets.isNotEmpty()) {
            Heading("Default")
            Panel {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    sets.sets.forEach { set ->
                        FilterChip(selected = sets.defaultId == set.id, onClick = { onChange(defaultChange(set.id)) },
                            label = { Text(set.name) })
                    }
                    FilterChip(selected = sets.byId(sets.defaultId) == null, onClick = { onChange(defaultChange(null)) },
                        label = { Text("Any time") })
                }
            }
        }

        Heading("Default estimate")
        Panel {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(30L, 60L).forEach { minutes ->
                    FilterChip(selected = sets.defaultEstimate == minutes * 60_000,
                        onClick = { onChange(estimateChange(minutes)) }, label = { Text("$minutes min") })
                }
            }
        }

        Heading("When time is short, favour")
        Panel {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Prefer.entries.forEach { choice ->
                    FilterChip(selected = sets.prefer == choice,
                        onClick = { onChange(preferChange(choice)) }, label = { Text(choice.label) })
                }
            }
        }

        Heading("Lock started time blocks")
        Panel {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(false to "Off", true to "On").forEach { (on, label) ->
                    FilterChip(selected = sets.lockStarted == on,
                        onClick = { onChange(lockChange(on)) }, label = { Text(label) })
                }
            }
        }

        Heading("Buffer days")
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${sets.bufferDays}", Modifier.weight(1f))
                TextButton(enabled = sets.bufferDays > 0,
                    onClick = { onChange(bufferDaysChange(sets.bufferDays - 1)) }) { Text("−") }
                TextButton(enabled = sets.bufferDays < MAX_BUFFER_DAYS,
                    onClick = { onChange(bufferDaysChange(sets.bufferDays + 1)) }) { Text("+") }
            }
        }

        Heading("Default buffer")
        Panel {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0, 5, 15, 30).forEach { minutes ->
                    FilterChip(selected = sets.bufferMinutes == minutes, onClick = { onChange(bufferChange(minutes)) },
                        label = { Text(if (minutes == 0) "None" else "$minutes min") })
                }
            }
        }

        Heading("Daily max", Modifier.bringIntoViewRequester(max))
        Panel { DailyMax(hours) { onChange(maxChanges(it)) } }

        Heading("Days off", Modifier.bringIntoViewRequester(off))
        var removing by remember { mutableStateOf<LocalDate?>(null) }
        // Days already gone are dropped the next time the list is changed.
        val upcoming = hours.daysOff.filter { it >= today }.sorted()
        if (upcoming.isNotEmpty()) Panel {
            upcoming.forEach { date ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(dateWords(date), Modifier.weight(1f))
                    Remove { removing = date }
                }
            }
        }
        DatePick("+ Day off", today) { onChange(daysOffChanges(hours.daysOff, upcoming.toSet() + it)) }
        removing?.let { date ->
            Confirm("Remove day off?", dateWords(date), "Remove", { removing = null }) {
                onChange(daysOffChanges(hours.daysOff, upcoming.toSet() - date))
            }
        }
    }
    if (naming) {
        NameDialog("New hours", "", { sets.nameProblem(it) }, { naming = false }) { name ->
            val id = UUID.randomUUID().toString().take(8)
            onChange(newSetChange(id, name))
            onOpen(id)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DailyMax(hours: WorkHours, onChange: (WorkHours) -> Unit) {
    val step = Duration.ofHours(1)
    val most = Duration.ofHours(16)
    MaxRow("Every day", hours.perDay, step, most) { onChange(hours.withEveryDay(it)) }
    Text("Exceptions", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelLarge)
    WeekStrip(hours.weekly.keys) { day ->
        onChange(
            if (day in hours.weekly) hours.copy(weekly = hours.weekly - day)
            else hours.copy(weekly = hours.weekly + (day to if (hours.perDay >= step) hours.perDay - step else step)),
        )
    }
    hours.weekly.keys.sorted().forEach { day ->
        MaxRow(dayName(day), hours.weekly.getValue(day), Duration.ZERO, most) { onChange(hours.copy(weekly = hours.weekly + (day to it))) }
    }
}

@Composable
private fun MaxRow(label: String, time: Duration, least: Duration, most: Duration, onChange: (Duration) -> Unit) {
    val step = Duration.ofHours(1)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        TextButton(enabled = time > least, onClick = { onChange(maxOf(least, time - step)) }) { Text("−") }
        Text(if (time.isZero) "0 h" else time.words())
        TextButton(enabled = time < most, onClick = { onChange(minOf(most, time + step)) }) { Text("+") }
    }
}

/** Seven days side by side; the picked ones are filled. */
@Composable
private fun WeekStrip(picked: Set<DayOfWeek>, onToggle: (DayOfWeek) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        DayOfWeek.entries.forEach { day ->
            val on = day in picked
            val colors = MaterialTheme.colorScheme
            Box(
                Modifier.weight(1f)
                    .background(if (on) colors.primary else colors.surfaceVariant, RoundedCornerShape(8.dp))
                    .toggleable(value = on, role = Role.Checkbox) { onToggle(day) }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(dayName(day).take(2), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge,
                    color = if (on) colors.onPrimary else colors.onSurfaceVariant)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetPage(
    set: HourSet,
    hours: WorkHours,
    today: LocalDate,
    uses: () -> List<String>,
    onOpen: (String?) -> Unit,
    onChange: (Map<String, String>) -> Unit,
    pickScript: ScriptPicker,
    draft: MutableState<Map<String, String>>,
    back: Boolean,
) {
    var deleting by remember { mutableStateOf(false) }
    var copying by remember { mutableStateOf<DayOfWeek?>(null) }
    val view = set.withDraft(draft.value)
    val changes = set.unsaved(draft.value)
    // Only a name being changed can be wrong: two devices may have stored the same one.
    val wrong = if (view.name == set.name) null else hours.sets.nameProblem(view.name, set.id)
    val dirty = changes.isNotEmpty() || view.name.isBlank()
    // What has been stored since it was typed is no longer a change.
    LaunchedEffect(set) { draft.value = set.pruned(draft.value) }
    fun edit(change: Map<String, String>) { draft.value = draft.value + change }
    val save: @Composable () -> Unit = {
        Button(enabled = dirty && wrong == null, onClick = { onChange(changes) }) { Text("Save") }
    }

    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (back) IconButton(onClick = { onOpen(null) }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "All hours")
            }
            Box(Modifier.weight(1f))
            if (dirty) TextButton(onClick = { draft.value = withoutSet(draft.value, set.id) }) { Text("Discard") }
            save()
        }
        OutlinedTextField(view.name, { edit(mapOf("set:${set.id}:name" to it)) }, Modifier.fillMaxWidth(),
            textStyle = MaterialTheme.typography.titleLarge, label = { Text("Name") }, singleLine = true,
            isError = wrong != null, supportingText = wrong?.let { { Text(it) } })
        Text("Tasks are scheduled during these hours", Modifier.padding(top = 8.dp, bottom = 4.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

        DayOfWeek.entries.forEach { day ->
            key(day) {
                val before = view.week[day.minus(1)].orEmpty()
                DayHours(
                    title = day.getDisplayName(TextStyle.FULL, Locale.US),
                    tag = "strip:${day.name}",
                    ranges = view.week[day].orEmpty(),
                    carried = maxOf(0, (before.maxOfOrNull { it.untilMinute } ?: 0) - DAY_MINUTES),
                    onChange = { edit(daysChange(set.id, setOf(day), it)) },
                ) {
                    IconButton(onClick = { copying = day }) {
                        Icon(FormIcons.Copy, contentDescription = "Copy ${dayName(day)} to other days")
                    }
                }
                HorizontalDivider()
            }
        }

        Heading("Dates")
        var removing by remember { mutableStateOf<LocalDate?>(null) }
        view.dates.keys.filter { it >= today }.sorted().forEach { date ->
            key(date) {
                DayHours(
                    title = dateWords(date),
                    tag = "strip:$date",
                    ranges = view.dates.getValue(date),
                    carried = 0,
                    onChange = { edit(dateChange(set.id, date, rangesText(it).ifEmpty { "off" })) },
                ) { Remove { removing = date } }
                HorizontalDivider()
            }
        }
        // A date picked but not yet given hours has none.
        DatePick("+ Date", today) { if (it !in view.dates) edit(dateChange(set.id, it, "off")) }
        removing?.let { date ->
            Confirm("Remove date?", dateWords(date), "Remove", { removing = null }) {
                edit(dateChange(set.id, date, null))
            }
        }

        Heading("Script")
        Script(set, hours.daysOff, today, onChange, pickScript)

        Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { deleting = true }) { Text("Delete hours", color = MaterialTheme.colorScheme.error) }
            Box(Modifier.weight(1f))
            // The page is long, so Save is here as well once there is something to save.
            if (dirty) save()
        }
    }
    copying?.let { from ->
        CopyDialog(from, view.week[from].orEmpty(), { copying = null }) { to ->
            edit(daysChange(set.id, to, view.week[from].orEmpty()))
        }
    }
    if (deleting) {
        val used = remember { uses() }
        Confirm("Delete ${set.name}?", if (used.isEmpty()) "Not used" else "Used by: " + used.joinToString(", "), "Delete",
            { deleting = false }) {
            onOpen(null)
            draft.value = withoutSet(draft.value, set.id)
            onChange(deleteChange(set.id) + if (hours.sets.defaultId == set.id) defaultChange(null) else emptyMap())
        }
    }
}

/** A day or a date: its name, "+", what else [actions] offers, the strip to draw on and each range's times. */
@Composable
private fun DayHours(
    title: String,
    tag: String,
    ranges: List<DailyHours>,
    carried: Int,
    onChange: (List<DailyHours>) -> Unit,
    actions: @Composable () -> Unit,
) {
    var drawing by remember { mutableStateOf<DailyHours?>(null) }
    val next = nextRange(ranges.sortedBy { it.start })
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            drawing?.let {
                Text(timesText(listOf(it)), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary)
            }
            IconButton(enabled = next != null, onClick = { next?.let { onChange(ranges + it) } }) {
                Icon(Icons.Default.Add, contentDescription = "Add time, $title")
            }
            actions()
        }
        DayStrip(ranges, carried, tag, "$title, " + timesText(ranges).ifEmpty { "None" }, { drawing = it }, onChange)
        Ranges(title, ranges, onChange)
    }
}

/** Puts one day's hours on the others picked, replacing what they had. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CopyDialog(
    from: DayOfWeek, ranges: List<DailyHours>, onDismiss: () -> Unit, onCopy: (Set<DayOfWeek>) -> Unit,
) {
    var picked by remember { mutableStateOf(emptySet<DayOfWeek>()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Copy ${dayName(from)} to") },
        text = {
            Column {
                Text(timesText(ranges).ifEmpty { "None" })
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DayOfWeek.entries.filter { it != from }.forEach { day ->
                        FilterChip(selected = day in picked,
                            onClick = { picked = if (day in picked) picked - day else picked + day },
                            label = { Text(dayName(day)) })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = picked.isNotEmpty(), onClick = { onDismiss(); onCopy(picked) }) { Text("Copy") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun Script(
    set: HourSet,
    daysOff: Set<LocalDate>,
    today: LocalDate,
    onChange: (Map<String, String>) -> Unit,
    pickScript: ScriptPicker,
) {
    var problem by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf(false) }
    val has = !set.script.isNullOrBlank()
    // Off the UI thread, since a script may run until it is stopped.
    val preview by produceState<HoursPreview?>(null, set, daysOff, today) {
        value = if (!has) null else withContext(Dispatchers.Default) { upcomingDates(set, daysOff, today) }
    }
    if (has) Text(set.scriptName ?: "Script")
    Row(verticalAlignment = Alignment.CenterVertically) {
        pickScript { name, bytes ->
            problem = if (bytes == null) "Could not read the file" else try {
                onChange(pickedScript(set.id, name, bytes))
                null
            } catch (e: IllegalArgumentException) {
                e.message
            }
        }
        if (has) Remove { removing = true }
    }
    (problem ?: preview?.error)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    preview?.days?.forEach { day ->
        Row {
            Text(dateWords(day.date), Modifier.width(112.dp), style = MaterialTheme.typography.bodySmall)
            Text(timesText(day.ranges).ifEmpty { "None" }, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (removing) {
        Confirm("Remove script?", set.scriptName ?: "Script", "Remove", { removing = false }) {
            problem = null
            onChange(scriptChange(set.id, ""))
        }
    }
}

/** Start, end and a bin for each range. A range ends the next day only when asked to. */
@Composable
private fun Ranges(title: String, ranges: List<DailyHours>, onChange: (List<DailyHours>) -> Unit) {
    val sorted = ranges.sortedBy { it.start }
    var overnight by remember(ranges) { mutableStateOf<Pair<Int, DailyHours>?>(null) }
    var problem by remember(ranges) { mutableStateOf<String?>(null) }
    fun put(index: Int, range: DailyHours) = onChange(sorted.toMutableList().also { it[index] = range })
    fun set(index: Int, start: LocalTime, end: LocalTime) {
        val was = sorted[index]
        when {
            start == end -> problem = "End is the same as start"
            end < start && was.end > was.start -> overnight = index to dailyHours(start, end)
            else -> put(index, dailyHours(start, end))
        }
    }
    Column {
        var removing by remember(ranges) { mutableStateOf<DailyHours?>(null) }
        removing?.let { range ->
            Confirm("Remove time?", timesText(listOf(range)), "Remove", { removing = null }) { onChange(sorted - range) }
        }
        sorted.forEachIndexed { index, range ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ClockButton(range.start, outlined = true,
                    modifier = Modifier.semantics { contentDescription = "$title start ${clockText(range.start)}" },
                ) { set(index, it, range.end) }
                Text("–")
                ClockButton(range.end, outlined = true,
                    modifier = Modifier.semantics { contentDescription = "$title end ${clockText(range.end)}" },
                ) { set(index, range.start, it) }
                if (range.end < range.start && range.untilMinute > DAY_MINUTES) {
                    Text("next day", style = MaterialTheme.typography.bodySmall)
                }
                IconButton(onClick = { removing = range }) {
                    Icon(Icons.Default.Delete, tint = MaterialTheme.colorScheme.error,
                        contentDescription = "Remove $title ${timesText(listOf(range))}")
                }
            }
        }
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    overnight?.let { (index, range) ->
        Confirm("Ends the next day?", timesText(listOf(range)), "Overnight", { overnight = null }) { put(index, range) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClockButton(value: LocalTime, modifier: Modifier = Modifier, outlined: Boolean = false, onPick: (LocalTime) -> Unit) {
    var open by remember { mutableStateOf(false) }
    if (outlined) OutlinedButton(onClick = { open = true }, modifier = modifier) { Text(clockText(value)) }
    else TextButton(onClick = { open = true }, modifier = modifier) { Text(clockText(value)) }
    if (open) {
        val state = rememberTimePickerState(value.hour, value.minute)
        AlertDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = { open = false; onPick(LocalTime.of(state.hour, state.minute)) }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } },
            text = { TimePicker(state) },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DatePick(label: String, today: LocalDate, onPick: (LocalDate) -> Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }) { Text(label) }
    if (open) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = today.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = {
                    open = false
                    state.selectedDateMillis?.let { onPick(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
}

@Composable
private fun NameDialog(
    title: String, start: String, problem: (String) -> String?, onDismiss: () -> Unit, onSave: (String) -> Unit,
) {
    var name by remember { mutableStateOf(start) }
    val wrong = problem(name)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true,
                isError = wrong != null && name.isNotEmpty(),
                supportingText = wrong?.takeIf { name.isNotEmpty() }?.let { { Text(it) } })
        },
        confirmButton = { TextButton(enabled = wrong == null, onClick = { onDismiss(); onSave(name) }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun Confirm(title: String, text: String, action: String, onDismiss: () -> Unit, onYes: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = { onDismiss(); onYes() }) { Text(action) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private fun dayName(day: DayOfWeek) = day.getDisplayName(TextStyle.SHORT, Locale.US)

private fun dateWords(date: LocalDate) = date.format(DateTimeFormatter.ofPattern("EEE MMM d", Locale.US))
