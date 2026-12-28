package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.scheduling.DailyHours
import com.lifeops.briefing.scheduling.HourSet
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.availableClear
import com.lifeops.briefing.scheduling.availableStart
import com.lifeops.briefing.scheduling.dailyHours
import com.lifeops.briefing.scheduling.dateChange
import com.lifeops.briefing.scheduling.dayChange
import com.lifeops.briefing.scheduling.nextRange
import com.lifeops.briefing.scheduling.rangesText
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** When there is time for tasks with no hours of their own: the default set, or any time. */
@Composable
fun AvailabilityEditor(
    sets: HourSets,
    today: LocalDate,
    onChange: (Map<String, String>) -> Unit,
    pickDate: @Composable ((LocalDate) -> Unit) -> Unit,
) {
    val set = sets.byId(sets.defaultId)
    Column {
        Text("Available", style = MaterialTheme.typography.titleSmall)
        if (set == null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Any time")
                TextButton(onClick = { onChange(availableStart()) }) { Text("Set hours") }
            }
        } else {
            HoursFields(set, sets.daysOff, today, onChange, pickDate)
            TextButton(onClick = { onChange(availableClear(set.id)) }) { Text("Any time") }
        }
    }
}

/** A set's ranges for each weekday, and its changes on a date. */
@Composable
internal fun HoursFields(
    set: HourSet,
    daysOff: Set<LocalDate>,
    today: LocalDate,
    onChange: (Map<String, String>) -> Unit,
    pickDate: @Composable ((LocalDate) -> Unit) -> Unit,
) {
    DayOfWeek.entries.forEach { day ->
        RangeRows(day.getDisplayName(TextStyle.SHORT, Locale.US), set.week[day].orEmpty()) {
            onChange(dayChange(set.id, day, rangesText(it)))
        }
    }
    // A date picked but not yet given hours is off.
    set.dates.keys.filter { it >= today }.sorted().forEach { date ->
        val label = date.format(DateTimeFormatter.ofPattern("EEE MMM d", Locale.US))
        RangeRows(label, set.dates.getValue(date)) {
            onChange(dateChange(set.id, date, rangesText(it).ifEmpty { "off" }))
        }
        TextButton(onClick = { onChange(dateChange(set.id, date, null)) }) { Text("Remove $label") }
    }
    pickDate { date -> onChange(dateChange(set.id, date, "off")) }
    ScriptFields(set, daysOff, today, onChange)
}

/** One day: a row of start and end for each range, "Off" with none. */
@Composable
private fun RangeRows(label: String, ranges: List<DailyHours>, onChange: (List<DailyHours>) -> Unit) {
    val sorted = ranges.sortedBy { it.start }
    val next = nextRange(sorted)
    @Composable
    fun add() {
        if (next != null) TextButton(onClick = { onChange(sorted + next) }) { Text("+") }
    }
    Column {
        if (sorted.isEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.width(96.dp))
            Text("Off")
            add()
        }
        sorted.forEachIndexed { index, range ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (index == 0) label else "", Modifier.width(96.dp))
                ClockButton(range.start) { onChange(sorted.toMutableList().also { all -> all[index] = dailyHours(it, range.end) }) }
                Text("–")
                ClockButton(range.end) { onChange(sorted.toMutableList().also { all -> all[index] = dailyHours(range.start, it) }) }
                TextButton(onClick = { onChange(sorted.filterIndexed { i, _ -> i != index }) }) { Text("×") }
                if (index == sorted.lastIndex) add()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClockButton(value: LocalTime, onPick: (LocalTime) -> Unit) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text(value.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))) }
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
