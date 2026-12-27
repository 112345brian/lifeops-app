package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.lifeops.briefing.scheduling.ANY_TIME
import com.lifeops.briefing.scheduling.HourSet
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.dateChange
import com.lifeops.briefing.scheduling.dayChange
import com.lifeops.briefing.scheduling.defaultChange
import com.lifeops.briefing.scheduling.deleteChange
import com.lifeops.briefing.scheduling.listChange
import com.lifeops.briefing.scheduling.nameChange
import com.lifeops.briefing.scheduling.rangesText
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import java.util.UUID

/** Named scheduling hours: each set's weekdays and dates, the default and each
 * list's. [onChange] takes the keys to write; [pickDate] is the platform's way
 * to pick a date. */
@Composable
fun HourSetsEditor(
    sets: HourSets,
    lists: List<String>,
    today: LocalDate,
    onChange: (Map<String, String>) -> Unit,
    pickDate: @Composable ((LocalDate) -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf<String?>(null) }
    Column {
        Text("Scheduling hours", style = MaterialTheme.typography.titleSmall)
        sets.sets.forEach { set ->
            TextButton(onClick = { open = if (open == set.id) null else set.id }) { Text(set.name) }
            if (open == set.id) SetFields(set, today, onChange, pickDate)
        }
        TextButton(onClick = {
            val id = UUID.randomUUID().toString().take(8)
            open = id
            onChange(nameChange(id, "Hours ${sets.sets.size + 1}"))
        }) { Text("Add hours") }
        if (sets.sets.isNotEmpty()) {
            Choice("Default", sets.byId(sets.defaultId)?.name ?: "Any time",
                listOf(null to "Any time") + sets.sets.map { it.id to it.name }) { onChange(defaultChange(it)) }
            lists.forEach { list ->
                val picked = sets.lists[list]
                Choice(list, if (picked == "any") "Any time" else sets.byId(picked)?.name ?: "Default",
                    listOf(null to "Default", ANY_TIME to "Any time") + sets.sets.map { it.id to it.name }) {
                    onChange(listChange(list, it))
                }
            }
        }
    }
}

/** One task's own hours; [spec] is as the task stores it. */
@Composable
fun HoursChoice(spec: String?, sets: HourSets, onPick: (String?) -> Unit) {
    if (sets.sets.isEmpty()) return
    Choice("Hours", spec?.let(sets::label) ?: "Default",
        listOf(null to "Default", ANY_TIME to "Any time") + sets.sets.map { "@${it.id}" to it.name }, onPick)
}

@Composable
private fun Choice(title: String, value: String, options: List<Pair<String?, String>>, onPick: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title)
        Box {
            TextButton(onClick = { open = true }) { Text(value) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { (key, label) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = { open = false; onPick(key) })
                }
            }
        }
    }
}

@Composable
private fun SetFields(
    set: HourSet,
    today: LocalDate,
    onChange: (Map<String, String>) -> Unit,
    pickDate: @Composable ((LocalDate) -> Unit) -> Unit,
) {
    SavedField("Name", set.name, set.id, { require(it.isNotBlank()) }) { onChange(nameChange(set.id, it)) }
    DayOfWeek.entries.forEach { day ->
        SavedField(day.getDisplayName(TextStyle.SHORT, Locale.US), rangesText(set.week[day].orEmpty()), set.id,
            { dayChange(set.id, day, it) }) { onChange(dayChange(set.id, day, it)) }
    }
    // A date picked but not yet given hours is shown as off.
    set.dates.keys.filter { it >= today }.sorted().forEach { date ->
        val label = date.format(DateTimeFormatter.ofPattern("EEE MMM d", Locale.US))
        SavedField(label, rangesText(set.dates.getValue(date)), set.id, { dateChange(set.id, date, it) }) {
            onChange(dateChange(set.id, date, it.ifBlank { "off" }))
        }
        TextButton(onClick = { onChange(dateChange(set.id, date, null)) }) { Text("Remove $label") }
    }
    pickDate { date -> onChange(dateChange(set.id, date, "off")) }
    TextButton(onClick = { onChange(deleteChange(set.id)) }) { Text("Delete") }
}

/** Saved with its button, so half-typed hours are never stored. */
@Composable
private fun SavedField(label: String, stored: String, owner: String, check: (String) -> Unit, save: (String) -> Unit) {
    var text by remember(owner, label, stored) { mutableStateOf(stored) }
    val valid = runCatching { check(text) }.isSuccess
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(text, { text = it }, label = { Text(label) }, isError = !valid, singleLine = true,
            modifier = Modifier.weight(1f))
        if (text != stored) TextButton(enabled = valid, onClick = { save(text) }) { Text("Save") }
    }
}
