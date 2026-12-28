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
import com.lifeops.briefing.scheduling.AVAILABLE
import com.lifeops.briefing.scheduling.HourSet
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.defaultChange
import com.lifeops.briefing.scheduling.deleteChange
import com.lifeops.briefing.scheduling.listChange
import com.lifeops.briefing.scheduling.nameChange
import java.time.LocalDate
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
        sets.pools.forEach { set ->
            TextButton(onClick = { open = if (open == set.id) null else set.id }) { Text(set.name) }
            if (open == set.id) SetFields(set, sets.daysOff, today, onChange, pickDate)
        }
        TextButton(onClick = {
            val id = UUID.randomUUID().toString().take(8)
            open = id
            onChange(nameChange(id, "Hours ${sets.pools.size + 1}"))
        }) { Text("Add hours") }
        if (sets.pools.isNotEmpty()) {
            Choice("Default", sets.byId(sets.defaultId)?.name ?: "Any time",
                listOf(null to "Any time") + sets.sets.map { it.id to it.name }) { onChange(defaultChange(it)) }
            lists.forEach { list ->
                val picked = sets.lists[list]
                val value = if (picked == "any") ANY_TIME else sets.picked(picked).joinToString(",") { "@${it.id}" }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(list)
                    HoursPicker(sets, value, { onChange(listChange(list, it)) })
                }
            }
        }
    }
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
    daysOff: Set<LocalDate>,
    today: LocalDate,
    onChange: (Map<String, String>) -> Unit,
    pickDate: @Composable ((LocalDate) -> Unit) -> Unit,
) {
    SavedField("Name", set.name, set.id, { require(it.isNotBlank()) }) { onChange(nameChange(set.id, it)) }
    HoursFields(set, daysOff, today, onChange, pickDate)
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
