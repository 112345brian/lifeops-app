package com.lifeops.briefing.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.lifeops.briefing.planningHours
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.PastTask
import com.lifeops.briefing.TaskDetails
import com.lifeops.briefing.learnedEstimate
import com.lifeops.briefing.partsLabel
import com.lifeops.briefing.suggestKind
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.data.TaskOptions
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import kotlin.math.abs
import java.time.format.TextStyle
import java.util.Locale
import com.lifeops.briefing.tasks.QuickAdd
import com.lifeops.briefing.tasks.parseQuickAdd
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** What the add and edit forms save. */
data class TaskDraft(
    val title: String,
    val minutes: Long,
    val deadlineEpochMillis: Long?,
    val priority: Int,
    val recurrence: Recurrence?,
    /** Blank for none. */
    val kind: String,
    /** The user did not give [minutes]. */
    val estimateGuessed: Boolean,
    val options: TaskOptions = TaskOptions(),
)

/** Add a task, or change [task]. Only the title is needed; the rest is learned or defaulted.
 * A new task's line is read ("essay 2h friday"); what is picked below wins over it.
 * [initialText] came from another app, so it is read only once edited. */
@Composable
fun TaskEditor(
    task: OwnedTaskEntity?,
    busy: Boolean,
    initialText: String? = null,
    /** Earlier tasks, to suggest a kind and fill in an estimate the user has not typed. */
    past: List<PastTask> = emptyList(),
    onBadInput: (String) -> Unit,
    onSave: (TaskDraft) -> Unit,
) {
    val zone = ZoneId.systemDefault()
    var title by remember(task?.id) { mutableStateOf(task?.title ?: initialText.orEmpty()) }
    var asTyped by remember(task?.id) { mutableStateOf(false) }
    // Null until the user gives one; what is shown meanwhile is learned.
    var pickedMinutes by remember(task?.id) {
        mutableStateOf(task?.takeIf { !it.estimateGuessed }?.let { "${it.estimatedDurationMillis / 60_000}" })
    }
    var typedKind by remember(task?.id) { mutableStateOf(task?.let { it.kind.orEmpty() }) }
    var pickedDeadline by remember(task?.id) {
        mutableStateOf(task?.deadlineEpochMillis?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), zone) })
    }
    var pickedPriority by remember(task?.id) { mutableStateOf(task?.priority) }
    var pickedRepeat by remember(task?.id) { mutableStateOf(Recurrence.parse(task?.recurrenceJson)) }
    var repeatPicked by remember(task?.id) { mutableStateOf(task != null) }
    // Shown only while it means something: still ahead, or carried on to repeats.
    var from by remember(task?.id) {
        mutableStateOf(task?.takeIf {
            it.earliestStartEpochMillis > System.currentTimeMillis() || Recurrence.parse(it.recurrenceJson)?.leadMinutes != null
        }?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it.earliestStartEpochMillis), zone) })
    }
    var listName by remember(task?.id) { mutableStateOf(task?.listName.orEmpty()) }
    val context = LocalContext.current
    val sets = remember(task?.id) { planningHours(context).sets }
    var hours by remember(task?.id) { mutableStateOf(sets.label(task?.hoursSpec)) }
    var block by remember(task?.id) {
        mutableStateOf(if (task?.wholeBlock == true) 0L else (task?.minimumBlockMillis ?: (15 * 60_000L)) / 60_000)
    }
    var dropIfMissed by remember(task?.id) { mutableStateOf(task?.dropIfMissed ?: false) }
    var details by remember(task?.id) {
        mutableStateOf(task?.let {
            TaskDetails(it.notes, it.location, it.colour, it.bufferBeforeMinutes, it.bufferAfterMinutes)
        } ?: TaskDetails())
    }

    val found = if (task == null && title != initialText) {
        parseQuickAdd(title, LocalDateTime.now()).takeIf { it.understoodSomething }
    } else {
        null
    }
    val read = found.takeUnless { asTyped }
    val guess = if (typedKind == null) suggestKind(read?.title ?: title, past) else null
    val kind = typedKind ?: guess?.kind.orEmpty()
    val learned = learnedEstimate(kind, past)
    val minutes = pickedMinutes ?: read?.minutes?.toString() ?: "${learned.millis / 60_000}"
    val deadline = pickedDeadline ?: read?.deadline
    val priority = pickedPriority ?: read?.priority ?: 0
    val repeat = if (repeatPicked) pickedRepeat else {
        read?.repeat?.let { Recurrence.parse(it.toJson(read.deadline)) }
    }

    fun save() {
        if (busy || title.isBlank()) return
        val estimate = minutes.toLongOrNull()?.takeIf { it in 1..525600 }
            ?: return onBadInput("Minutes must be 1 to 525600.")
        val due = deadline?.atZone(zone)?.toInstant()?.toEpochMilli()
        val rule = repeat?.let {
            if (it.unit != Recurrence.Unit.MONTH) it else it.copy(dayOfMonth = deadline?.dayOfMonth ?: it.dayOfMonth)
        }
        val guessed = pickedMinutes == null && read?.minutes == null
        if (runCatching { sets.spec(hours) }.isFailure) {
            return onBadInput("Hours: a set name or mon-fri 09:00-17:00.")
        }
        val options = TaskOptions(
            availableFrom = from?.atZone(zone)?.toInstant()?.toEpochMilli(), listName = listName, hours = hours,
            wholeBlock = block == 0L, dropIfMissed = dropIfMissed && rule != null,
            minimumBlockMillis = (if (block == 0L) 15 else block) * 60_000,
            details = details,
        )
        onSave(TaskDraft(read?.title ?: title, estimate, due, priority, rule, kind, guessed, options))
        if (task == null) {
            title = ""; asTyped = false; pickedMinutes = null; typedKind = null; pickedDeadline = null
            pickedPriority = null; pickedRepeat = null; repeatPicked = false
            from = null; hours = ""; block = 15; dropIfMissed = false; details = TaskDetails()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(title, { title = it }, label = { Text("Task") }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { save() }), modifier = Modifier.fillMaxWidth())
        // Under the title, the only required field, so the keyboard never covers it.
        Button(enabled = !busy && title.isNotBlank(), onClick = ::save) { Text(if (task == null) "Add" else "Save") }
        if (found != null) {
            if (read != null) {
                Text(read.title, style = MaterialTheme.typography.titleSmall)
                val saved = QuickAdd(read.title, minutes.toLongOrNull(), deadline, priority.takeIf { it > 0 })
                val every = repeatLabel(repeat?.toJson())
                Text(listOfNotNull(saved.summary(), every).filter { it.isNotEmpty() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall)
            }
            FilterChip(selected = asTyped, onClick = { asTyped = !asTyped }, label = { Text("As typed") })
        }
        OutlinedTextField(kind, { typedKind = it }, label = { Text("Kind") }, singleLine = true,
            supportingText = guess?.let { { Text(it.why) } }, modifier = Modifier.fillMaxWidth())
        Choices(listOf(15, 30, 60, 120).map { "$it" to if (it < 60) "$it min" else "${it / 60} h" }, minutes) { pickedMinutes = it }
        OutlinedTextField(minutes, { pickedMinutes = it }, label = { Text("Minutes") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
        listOfNotNull(learned.why, partsLabel(kind, past)).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val due = deadline
            DateButton(due?.toLocalDate(), "Deadline") { pickedDeadline = it.atTime(due?.toLocalTime() ?: LocalTime.of(17, 0)) }
            if (due != null) {
                TimeButton(due.toLocalTime()) { pickedDeadline = due.toLocalDate().atTime(it) }
                if (pickedDeadline != null) TextButton(onClick = { pickedDeadline = null }) { Text("Clear") }
            }
        }
        Choices(listOf(0 to "Normal", 1 to "High", 2 to "ASAP"), priority) { pickedPriority = it }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val opens = from
            DateButton(opens?.toLocalDate(), "Available from") { from = it.atTime(opens?.toLocalTime() ?: LocalTime.MIDNIGHT) }
            if (opens != null) {
                TimeButton(opens.toLocalTime()) { from = opens.toLocalDate().atTime(it) }
                TextButton(onClick = { from = null }) { Text("Clear") }
            }
        }
        OutlinedTextField(listName, { listName = it }, label = { Text("List") }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        // Once there are named sets they replace the presets.
        val choices = if (sets.sets.isEmpty()) HOUR_PRESETS else {
            listOf("" to "Default", "Any time" to "Any time") + sets.sets.map { it.name to it.name }
        }
        Choices(choices, hours) { hours = it }
        OutlinedTextField(hours, { hours = it }, label = { Text("Hours") }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        TaskDetailsFields(details) { details = it }
        Text("Shortest block", style = MaterialTheme.typography.labelLarge)
        Choices(listOf(15L to "15 min", 30L to "30 min", 60L to "1 h", 0L to "All"), block) { block = it }
        val units = listOf(
            null to "Once", (Recurrence.Unit.DAY to false) to "Daily", (Recurrence.Unit.DAY to true) to "Weekdays",
            (Recurrence.Unit.WEEK to false) to "Weekly", (Recurrence.Unit.MONTH to false) to "Monthly",
            (Recurrence.Unit.YEAR to false) to "Yearly",
        )
        Choices(units, repeat?.let { it.unit to it.weekdays }) { picked ->
            val after = repeat?.afterDone == true
            repeatPicked = true
            pickedRepeat = picked?.let { (unit, weekdays) -> Recurrence(1, unit, afterDone = after, weekdays = weekdays) }
        }
        repeat?.takeIf { !it.weekdays }?.let { rule ->
            Choices(listOf(1, 2, 3, 4, 6).map { it to if (it == 1) "Every" else "Every $it" }, rule.every) {
                repeatPicked = true
                pickedRepeat = rule.copy(every = it)
            }
            var typed by remember(task?.id, rule.every) { mutableStateOf("${rule.every}") }
            OutlinedTextField(typed, { text ->
                typed = text
                text.toIntOrNull()?.takeIf { it in 1..1000 }?.let {
                    repeatPicked = true
                    pickedRepeat = rule.copy(every = it)
                }
            }, label = { Text("Every") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
        }
        repeat?.takeIf { it.unit == Recurrence.Unit.MONTH }?.let { rule -> deadline?.toLocalDate()?.let { date ->
            Choices(monthPatterns(date), Triple(rule.days, rule.positions, rule.monthDays)) { (days, positions, monthDays) ->
                repeatPicked = true
                pickedRepeat = rule.copy(days = days, positions = positions, monthDays = monthDays)
            }
        } }
        repeat?.takeIf { it.unit == Recurrence.Unit.WEEK }?.let { rule ->
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DayOfWeek.values().forEach { day ->
                    FilterChip(selected = day in rule.days, label = { Text(shortDay(day)) }, onClick = {
                        repeatPicked = true
                        pickedRepeat = rule.copy(days = if (day in rule.days) rule.days - day else rule.days + day)
                    })
                }
            }
        }
        repeat?.let { rule ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DateButton(rule.until, "Ends") {
                    repeatPicked = true
                    pickedRepeat = rule.copy(until = it)
                }
                if (rule.until != null) {
                    TextButton(onClick = {
                        repeatPicked = true
                        pickedRepeat = rule.copy(until = null)
                    }) { Text("Clear") }
                }
            }
            OutlinedTextField(rule.count?.toString().orEmpty(), { text ->
                repeatPicked = true
                pickedRepeat = rule.copy(count = text.toIntOrNull()?.takeIf { it in 1..100_000 })
            }, label = { Text("Times left") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
        }
        if (repeat != null) {
            FilterChip(selected = dropIfMissed, onClick = { dropIfMissed = !dropIfMissed }, label = { Text("Drop if missed") })
        }
        // Without a deadline there is no schedule to keep; it always counts from done.
        repeat?.takeIf { deadline != null }?.let { rule ->
            Choices(listOf(false to "On schedule", true to "After done"), rule.afterDone) {
                repeatPicked = true
                pickedRepeat = rule.copy(afterDone = it)
            }
        }
    }
}

@Composable
private fun <T> Choices(options: List<Pair<T, String>>, selected: T, onPick: (T) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, label) ->
            FilterChip(selected = selected == value, onClick = { onPick(value) }, label = { Text(label) })
        }
    }
}

private val HOUR_PRESETS = listOf(
    "" to "Default", "weekdays 09:00-17:00" to "Workdays 9–5", "daily 18:00-22:00" to "Evenings",
    "weekends 09:00-21:00" to "Weekends",
)

private fun shortDay(day: DayOfWeek) = day.getDisplayName(TextStyle.SHORT, Locale.US)

fun repeatLabel(recurrenceJson: String?): String? = Recurrence.parse(recurrenceJson)?.let {
    val unit = if (it.weekdays) "weekday" else it.unit.name.lowercase()
    val days = it.days.sorted().joinToString(", ", transform = ::shortDay)
    val which = it.positions.sorted().joinToString(", ", transform = ::ordinal)
    val dates = it.monthDays.sorted().joinToString(", ") { day -> if (day < 0) "${ordinal(day)} day" else "$day" }
    val months = it.months.sorted().joinToString(", ") { month -> Month.of(month).getDisplayName(TextStyle.SHORT, Locale.US) }
    val on = listOf(which, days, dates).filter(String::isNotEmpty).joinToString(" ")
    (if (it.every == 1) "Every $unit" else "Every ${it.every} ${unit}s") +
        (if (on.isEmpty()) "" else " on $on") + (if (months.isEmpty()) "" else " in $months") +
        (if (it.afterDone) " after done" else "") + (it.until?.let { date -> " until $date" } ?: "") +
        (it.count?.let { left -> ", $left left" } ?: "")
}

/** "2nd"; negative numbers count from the end, so -1 is "last". */
private fun ordinal(n: Int): String {
    if (n == -1) return "last"
    val size = abs(n)
    val suffix = if (size % 100 in 11..13) "th" else when (size % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }
    return "$size$suffix" + if (n < 0) " last" else ""
}

/** The ways a monthly repeat can follow [date]: its number, its weekday, or the month's end. */
private fun monthPatterns(date: LocalDate): List<Pair<Triple<Set<DayOfWeek>, Set<Int>, Set<Int>>, String>> {
    val day = setOf(date.dayOfWeek)
    val nth = (date.dayOfMonth - 1) / 7 + 1
    val none = emptySet<Int>()
    return listOfNotNull(
        Triple(emptySet<DayOfWeek>(), none, none) to "Day ${date.dayOfMonth}",
        Triple(day, setOf(nth), none) to "${ordinal(nth)} ${shortDay(date.dayOfWeek)}",
        (Triple(day, setOf(-1), none) to "Last ${shortDay(date.dayOfWeek)}")
            .takeIf { date.dayOfMonth + 7 > date.lengthOfMonth() },
        (Triple(emptySet<DayOfWeek>(), none, setOf(-1)) to "Last day")
            .takeIf { date.dayOfMonth == date.lengthOfMonth() },
    )
}
