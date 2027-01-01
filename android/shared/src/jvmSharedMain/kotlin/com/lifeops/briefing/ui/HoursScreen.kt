package com.lifeops.briefing.ui

import com.lifeops.briefing.scheduling.estimateChange
import com.lifeops.briefing.scheduling.Prefer
import com.lifeops.briefing.scheduling.preferChange
import com.lifeops.briefing.scheduling.lockChange
import com.lifeops.briefing.scheduling.bufferChange
import com.lifeops.briefing.scheduling.bufferDaysChange
import com.lifeops.briefing.scheduling.MAX_BUFFER_DAYS
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import com.lifeops.briefing.scheduling.timesText
import com.lifeops.briefing.scheduling.clockText
import com.lifeops.briefing.scheduling.ANY_TIME
import androidx.compose.material3.Surface
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import com.lifeops.briefing.scheduling.listChange
import com.lifeops.briefing.scheduling.maxChanges
import com.lifeops.briefing.scheduling.nameChange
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
 */
@Composable
fun HoursScreen(
    hours: WorkHours,
    lists: List<String>,
    tasks: List<Pair<String, String?>>,
    routines: List<Pair<String, String?>>,
    today: LocalDate,
    open: String?,
    onOpen: (String?) -> Unit,
    onChange: (Map<String, String>) -> Unit,
    pickScript: ScriptPicker,
    /** A limit to scroll to. */
    show: Limit? = null,
) {
    // Unfolded and on the computer there is room for the list and a set side by side.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 640.dp
        val set = hours.sets.byId(open) ?: if (wide) hours.sets.byId(hours.sets.defaultId) ?: hours.sets.sets.firstOrNull()
        else null
        @Composable
        fun page(set: HourSet) = key(set.id) {
            SetPage(set, hours, today, { hours.sets.uses(set.id, tasks, routines) }, onOpen, onChange, pickScript,
                back = !wide)
        }
        when {
            wide -> Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.width(300.dp)) { SetList(hours, lists, today, set?.id, onOpen, onChange, show) }
                Column(Modifier.weight(1f)) { set?.let { page(it) } }
            }
            set != null -> page(set)
            else -> SetList(hours, lists, today, null, onOpen, onChange, show)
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
    lists: List<String>,
    today: LocalDate,
    selected: String?,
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
                lists.forEach { list ->
                    val stored = sets.lists[list]
                    val value = if (stored == "any") ANY_TIME else sets.picked(stored).joinToString(",") { "@${it.id}" }
                    Text(list, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
                    HourChips(sets, value, { onChange(listChange(list, it)) })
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

@Composable
private fun SetPage(
    set: HourSet,
    hours: WorkHours,
    today: LocalDate,
    uses: () -> List<String>,
    onOpen: (String?) -> Unit,
    onChange: (Map<String, String>) -> Unit,
    pickScript: ScriptPicker,
    back: Boolean,
) {
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    // The weekdays being set together; at first, those that share the first day's hours.
    var days by remember {
        val first = DayOfWeek.entries.firstOrNull { !set.week[it].isNullOrEmpty() }
        mutableStateOf(DayOfWeek.entries.filter { first != null && set.week[it] == set.week[first] }.toSet())
    }
    Column(Modifier.fillMaxWidth()) {
        if (back) TextButton(onClick = { onOpen(null) }) { Text("‹ All hours") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(set.name, Modifier.weight(1f).clickable { renaming = true },
                style = MaterialTheme.typography.titleLarge)
            Box {
                TextButton(onClick = { menu = true }) { Text("⋮") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; renaming = true })
                    DropdownMenuItem(text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                        onClick = { menu = false; deleting = true })
                }
            }
        }

        Heading("Week")
        Panel {
            WeekStrip(days) { days = if (it in days) days - it else days + it }
            // What each day has, a line each.
            Spacer(Modifier.height(8.dp))
            DayOfWeek.entries.forEach { day ->
                Row {
                    val color = if (day in days) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                    Text(dayName(day), Modifier.width(48.dp), style = MaterialTheme.typography.bodySmall, color = color)
                    Text(timesText(set.week[day].orEmpty()).ifEmpty { "None" },
                        style = MaterialTheme.typography.bodySmall, color = color)
                }
            }
            if (days.isNotEmpty()) {
                val each = days.map { day -> set.week[day].orEmpty().sortedBy { it.start } }.distinct()
                var replacing by remember(days, set) { mutableStateOf<List<DailyHours>?>(null) }
                // Days that differ show none; setting them replaces what each had.
                val mixed = each.size > 1
                if (mixed) Text("Different times", style = MaterialTheme.typography.bodySmall)
                Ranges(if (mixed) emptyList() else each.single(), if (mixed) "" else "None") { next ->
                    if (mixed) replacing = next else onChange(daysChange(set.id, days, next))
                }
                replacing?.let { next ->
                    Confirm("Replace different times?", days.sorted().joinToString { dayName(it) }, "Replace",
                        { replacing = null }) { onChange(daysChange(set.id, days, next)) }
                }
            }
        }

        Heading("Dates")
        var removing by remember { mutableStateOf<LocalDate?>(null) }
        val dates = set.dates.keys.filter { it >= today }.sorted()
        if (dates.isNotEmpty()) Panel {
            dates.forEach { date ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(dateWords(date), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Remove { removing = date }
                }
                Ranges(set.dates.getValue(date), "None") {
                    onChange(dateChange(set.id, date, rangesText(it).ifEmpty { "off" }))
                }
            }
        }
        // A date picked but not yet given hours has none.
        DatePick("+ Date", today) { if (it !in set.dates) onChange(dateChange(set.id, it, "off")) }
        removing?.let { date ->
            Confirm("Remove date?", dateWords(date), "Remove", { removing = null }) {
                onChange(dateChange(set.id, date, null))
            }
        }

        Heading("Script")
        Script(set, hours.daysOff, today, onChange, pickScript)
    }
    if (renaming) {
        NameDialog("Rename", set.name, { hours.sets.nameProblem(it, set.id) }, { renaming = false }) {
            onChange(nameChange(set.id, it))
        }
    }
    if (deleting) {
        val used = remember { uses() }
        Confirm("Delete ${set.name}?", if (used.isEmpty()) "Not used" else "Used by: " + used.joinToString(", "), "Delete",
            { deleting = false }) {
            onOpen(null)
            onChange(deleteChange(set.id) + if (hours.sets.defaultId == set.id) defaultChange(null) else emptyMap())
        }
    }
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

/** A row of start and end for each range, then "+". A range ends the next day only when asked to. */
@Composable
private fun Ranges(ranges: List<DailyHours>, none: String, onChange: (List<DailyHours>) -> Unit) {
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                ClockButton(range.start) { set(index, it, range.end) }
                Text("–")
                ClockButton(range.end) { set(index, range.start, it) }
                if (range.end < range.start) Text("next day", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { removing = range }) { Text("×", color = MaterialTheme.colorScheme.error) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (sorted.isEmpty() && none.isNotEmpty()) Text(none, Modifier.padding(end = 8.dp))
            nextRange(sorted)?.let { next -> TextButton(onClick = { onChange(sorted + next) }) { Text("+ Time") } }
        }
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    overnight?.let { (index, range) ->
        Confirm("Ends the next day?", timesText(listOf(range)), "Overnight", { overnight = null }) { put(index, range) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClockButton(value: LocalTime, onPick: (LocalTime) -> Unit) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text(clockText(value)) }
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
