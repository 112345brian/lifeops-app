package com.lifeops.briefing.board

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** A field whose text is kept while it is half typed, and applied once it reads as a value. */
@Composable
internal fun <T> ParsedField(
    label: String,
    value: T,
    format: (T) -> String,
    parse: (String) -> T,
    onValue: (T) -> Unit,
    modifier: Modifier = Modifier,
    lines: Int = 1,
) {
    var text by remember { mutableStateOf(format(value)) }
    val read = runCatching { parse(text) }
    // Only a change from elsewhere rewrites what was typed.
    LaunchedEffect(value) { if (runCatching { parse(text) }.getOrNull() != value) text = format(value) }
    OutlinedTextField(
        text,
        { typed -> text = typed; runCatching { parse(typed) }.onSuccess(onValue) },
        modifier,
        label = { Text(label) },
        isError = read.isFailure,
        singleLine = lines == 1,
        minLines = lines,
    )
}

@Composable
internal fun StringField(label: String, value: String, onValue: (String) -> Unit, modifier: Modifier = Modifier.fillMaxWidth(), lines: Int = 1) =
    ParsedField(label, value, { it }, { it }, onValue, modifier, lines)

@Composable
internal fun IntField(label: String, value: Int, onValue: (Int) -> Unit, modifier: Modifier = Modifier) =
    ParsedField(label, value, { it.toString() }, { it.trim().toInt() }, onValue, modifier)

@Composable
internal fun <T> Pick(label: String, value: T, options: List<T>, name: (T) -> String, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text("$label: ${name(value)} ▾") }
        DropdownMenu(open, { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(name(option)) }, onClick = { open = false; onPick(option) })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DayChips(selected: Set<DayOfWeek>, onChange: (Set<DayOfWeek>) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        DayOfWeek.entries.forEach { day ->
            FilterChip(day in selected, { onChange(if (day in selected) selected - day else selected + day) },
                label = { Text(day.short().replaceFirstChar { it.uppercase() }) })
        }
    }
}

/** The kinds of condition the editor offers, with what a new one starts as. */
internal enum class ConditionKind(val label: String, val start: () -> Condition) {
    TIME("Time of day", { Condition.Time(LocalTime.of(9, 0), LocalTime.of(17, 0)) }),
    DAYS("Days of the week", { Condition.Days(DayOfWeek.entries.take(5).toSet()) }),
    DATES("Dates", { Condition.Dates(LocalDate.now(), LocalDate.now().plusDays(7)) }),
    NEAR("I am at a place", { Condition.Near("Home") }),
    EVENT("An event is near", { Condition.Event(60) }),
    TASKS("Tasks waiting", { Condition.Tasks(TaskFilter.OVERDUE, 1) }),
    HABITS("Habits due", { Condition.HabitsDue(1) }),
    HABIT("One habit done or not", { Condition.Habit("Gym", false) }),
    WEATHER("Weather", { Condition.Weather("rain") }),
    PUSHED("My server sent something", { Condition.Pushed("") }),
    SCRIPT("Script", { Condition.Script("function show(input) {\n  return input.hour >= 12;\n}") }),
}

private fun Condition.kind(): ConditionKind? = when (this) {
    is Condition.Time -> ConditionKind.TIME
    is Condition.Days -> ConditionKind.DAYS
    is Condition.Dates -> ConditionKind.DATES
    is Condition.Near -> ConditionKind.NEAR
    is Condition.Event -> ConditionKind.EVENT
    is Condition.Tasks -> ConditionKind.TASKS
    is Condition.HabitsDue -> ConditionKind.HABITS
    is Condition.Habit -> ConditionKind.HABIT
    is Condition.Weather -> ConditionKind.WEATHER
    is Condition.Pushed -> ConditionKind.PUSHED
    is Condition.Script -> ConditionKind.SCRIPT
    is Condition.All, is Condition.Any, is Condition.Not -> null
}

/** A condition as the editor's rows: some or all of a flat list, each maybe negated. */
internal data class ConditionRows(val any: Boolean, val rows: List<Condition>) {
    fun join(): Condition? = when {
        rows.isEmpty() -> null
        rows.size == 1 -> rows.single()
        any -> Condition.Any(rows)
        else -> Condition.All(rows)
    }

    companion object {
        /** Null when [condition] nests deeper than rows can show; it is then edited as JSON. */
        fun of(condition: Condition?): ConditionRows? {
            fun row(c: Condition) = c.kind() != null || (c is Condition.Not && c.of.kind() != null)
            val rows = when (condition) {
                null -> ConditionRows(false, emptyList())
                is Condition.All -> ConditionRows(false, condition.of)
                is Condition.Any -> ConditionRows(true, condition.of)
                else -> ConditionRows(false, listOf(condition))
            }
            return rows.takeIf { it.rows.all(::row) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConditionEditor(condition: Condition?, places: List<String>, empty: String, onChange: (Condition?) -> Unit) {
    val rows = ConditionRows.of(condition)
    if (rows == null) {
        Text("A nested condition: edit it in the board's JSON.")
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (rows.rows.isEmpty()) Text(empty)
        if (rows.rows.size > 1) {
            Pick("Match", rows.any, listOf(false, true), { if (it) "any of these" else "all of these" }) {
                onChange(rows.copy(any = it).join())
            }
        }
        rows.rows.forEachIndexed { index, row ->
            fun set(next: Condition?) = onChange(rows.copy(rows = rows.rows.mapIndexedNotNull { i, old ->
                if (i == index) next else old
            }).join())
            val negated = row is Condition.Not
            val inner = if (row is Condition.Not) row.of else row
            fun update(next: Condition) = set(if (negated) Condition.Not(next) else next)
            // Wraps, so large system fonts push a control down instead of off the screen.
            FlowRow(itemVerticalAlignment = Alignment.CenterVertically) {
                Pick("If", inner.kind()!!, ConditionKind.entries, { it.label }) { update(it.start()) }
                Checkbox(negated, { set(if (it) Condition.Not(inner) else inner) })
                Text("not")
                TextButton(onClick = { set(null) }) { Text("Remove") }
            }
            ConditionFields(inner, places, ::update)
        }
        TextButton(onClick = { onChange(rows.copy(rows = rows.rows + ConditionKind.TIME.start()).join()) }) {
            Text("Add a condition")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConditionFields(c: Condition, places: List<String>, set: (Condition) -> Unit) {
    val half = Modifier.padding(end = 8.dp).fillMaxWidth(0.45f)
    val hhmm = DateTimeFormatter.ofPattern("HH:mm")
    when (c) {
        is Condition.Time -> FlowRow {
            ParsedField("From", c.from, { it.format(hhmm) }, ::clock, { set(c.copy(from = it)) }, half)
            ParsedField("To", c.to, { it.format(hhmm) }, ::clock, { set(c.copy(to = it)) }, half)
        }
        is Condition.Days -> DayChips(c.days) { set(c.copy(days = it)) }
        is Condition.Dates -> FlowRow {
            ParsedField("From", c.from, { it.toString() }, { LocalDate.parse(it) }, { set(c.copy(from = it)) }, half)
            ParsedField("To", c.to, { it.toString() }, { LocalDate.parse(it) }, { set(c.copy(to = it)) }, half)
        }
        is Condition.Near -> Pick("Place", c.place, places, { it }) { set(c.copy(place = it)) }
        is Condition.Event -> FlowRow {
            IntField("Starts within minutes", c.withinMinutes, { set(c.copy(withinMinutes = it.coerceAtLeast(0))) }, half)
            StringField("Title contains", c.title, { set(c.copy(title = it)) }, half)
        }
        is Condition.Tasks -> Row(verticalAlignment = Alignment.CenterVertically) {
            Pick("Which", c.filter, TaskFilter.entries, { it.name.lowercase() }) { set(c.copy(filter = it)) }
            IntField("At least", c.atLeast, { set(c.copy(atLeast = it)) })
        }
        is Condition.HabitsDue -> IntField("At least", c.atLeast, { set(c.copy(atLeast = it)) })
        is Condition.Habit -> Column {
            StringField("Habit name", c.title, { set(c.copy(title = it)) })
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(c.done, { set(c.copy(done = it)) })
                Text("done today")
            }
        }
        is Condition.Weather -> FlowRow {
            StringField("Sky contains", c.contains, { set(c.copy(contains = it)) })
            ParsedField("Below °F", c.below, { it?.toString().orEmpty() },
                { it.trim().ifEmpty { null }?.toInt() }, { set(c.copy(below = it)) }, half)
            ParsedField("Above °F", c.above, { it?.toString().orEmpty() },
                { it.trim().ifEmpty { null }?.toInt() }, { set(c.copy(above = it)) }, half)
        }
        is Condition.Pushed -> StringField("Card key (blank: any)", c.key, { set(c.copy(key = it)) })
        is Condition.Script -> StringField("JavaScript: function show(input)", c.code, { set(c.copy(code = it)) }, lines = 4)
        is Condition.All, is Condition.Any, is Condition.Not -> Unit
    }
}

internal enum class BlockKind(val label: String, val start: () -> Block.Content) {
    WEATHER("Weather", { Block.Content.Weather }),
    COMMUTE("Commute", { Block.Content.Commute(to = "Home") }),
    CALENDAR("Calendar", { Block.Content.Calendar() }),
    TASKS("Tasks", { Block.Content.Tasks() }),
    HABITS("Habits", { Block.Content.Habits() }),
    NEWS("News", { Block.Content.News(emptyList()) }),
    TEXT("Text", { Block.Content.Text("Good {day}. It is {temp} {condition}.") }),
    PUSHED("From my server", { Block.Content.Pushed() }),
    SCRIPT("Script", { Block.Content.Script("function show(input) {\n  return input.tasks.length + \" tasks open\";\n}") }),
    AGENDA("Tasks and events", { Block.Content.Agenda() }),
    MONEY("Money", { Block.Content.Money }),
    GYM("Gym", { Block.Content.Gym }),
    COMING_UP("Coming up", { Block.Content.ComingUp() }),
}

internal fun Block.kind(): BlockKind = when (content) {
    Block.Content.Weather -> BlockKind.WEATHER
    is Block.Content.Commute -> BlockKind.COMMUTE
    is Block.Content.Calendar -> BlockKind.CALENDAR
    is Block.Content.Tasks -> BlockKind.TASKS
    is Block.Content.Habits -> BlockKind.HABITS
    is Block.Content.News -> BlockKind.NEWS
    is Block.Content.Text -> BlockKind.TEXT
    is Block.Content.Pushed -> BlockKind.PUSHED
    is Block.Content.Script -> BlockKind.SCRIPT
    is Block.Content.Agenda -> BlockKind.AGENDA
    Block.Content.Money -> BlockKind.MONEY
    Block.Content.Gym -> BlockKind.GYM
    is Block.Content.ComingUp -> BlockKind.COMING_UP
}

@Composable
internal fun BlockFields(block: Block, places: List<String>, onChange: (Block) -> Unit, onToday: Boolean = false) {
    fun set(content: Block.Content) = onChange(block.copy(content = content))
    val ends = listOf(HERE) + places
    when (val c = block.content) {
        Block.Content.Weather -> Unit
        is Block.Content.Commute -> Column {
            Pick("From", c.from, ends, { it }) { set(c.copy(from = it)) }
            Pick("To", c.to, ends, { it }) { set(c.copy(to = it)) }
            Pick("By", c.mode, TravelMode.entries, { it.name.lowercase() }) { set(c.copy(mode = it)) }
            IntField("Minutes, if typed by hand", c.minutes, { set(c.copy(minutes = it.coerceAtLeast(0))) })
        }
        is Block.Content.Calendar -> Row {
            IntField("Hours ahead", c.hours, { set(c.copy(hours = it.coerceAtLeast(1))) }, Modifier.fillMaxWidth(0.5f))
            IntField("How many", c.count, { set(c.copy(count = it.coerceIn(1, 20))) })
        }
        is Block.Content.Tasks -> Column {
            Pick("Which", c.filter, TaskFilter.entries, { it.name.lowercase() }) { set(c.copy(filter = it)) }
            IntField("How many", c.count, { set(c.copy(count = it.coerceIn(1, 20))) })
            StringField("Title contains", c.contains, { set(c.copy(contains = it)) })
        }
        is Block.Content.Habits -> Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(c.dueOnly, { set(c.copy(dueOnly = it)) })
                Text("Only those still due")
            }
            IntField("How many", c.count, { set(c.copy(count = it.coerceIn(1, 20))) })
            StringField("Title contains", c.contains, { set(c.copy(contains = it)) })
        }
        is Block.Content.News -> Column {
            ParsedField("RSS or Atom feed addresses, one a line", c.feeds, { it.joinToString("\n") },
                { text -> text.lines().map(String::trim).filter(String::isNotEmpty) },
                { set(c.copy(feeds = it)) }, Modifier.fillMaxWidth(), lines = 3)
            IntField("Headlines", c.count, { set(c.copy(count = it.coerceIn(1, 20))) })
        }
        is Block.Content.Text -> StringField("Text with {time} {date} {day} {temp} {condition}", c.text,
            { set(c.copy(text = it)) }, lines = 2)
        is Block.Content.Pushed -> StringField("Card key (blank: every card)", c.key, { set(c.copy(key = it)) })
        is Block.Content.Script -> StringField("JavaScript: function show(input)", c.code,
            { set(c.copy(code = it)) }, lines = 5)
        // Today lists the whole day, so a count would do nothing there.
        is Block.Content.Agenda -> if (!onToday) IntField("How many", c.count, { set(c.copy(count = it.coerceIn(1, 20))) })
        Block.Content.Money, Block.Content.Gym -> Unit
        is Block.Content.ComingUp -> IntField("How many", c.count, { set(c.copy(count = it.coerceIn(1, 20))) })
    }
}
