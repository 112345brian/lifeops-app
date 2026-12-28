package com.lifeops.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.namesSets
import com.lifeops.briefing.sync.RoutineEdit

/** One routine's window and start date, changed here and applied on the phone. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoutineWindowRow(
    title: String, sets: HourSets, window: String, notBefore: String, onSave: (String, String) -> Unit,
) {
    var editing by remember { mutableStateOf(false) }
    var typedWindow by remember(window, editing) { mutableStateOf(window) }
    var typedStart by remember(notBefore, editing) { mutableStateOf(notBefore) }
    var problem by remember(editing) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                // Sets that are all gone restrict nothing.
                val shown = if (namesSets(window)) sets.picked(window).joinToString(", ") { it.name } else window
                Text(listOf(shown.ifBlank { "Any time" }, notBefore.replace('T', ' ')).filter { it.isNotBlank() }
                    .joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { editing = !editing }) { Text(if (editing) "Cancel" else "Edit") }
        }
        if (editing) {
            val picked = if (namesSets(typedWindow)) sets.picked(typedWindow).map { it.id } else emptyList()
            if (sets.pools.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    sets.pools.forEach { set ->
                        FilterChip(selected = set.id in picked, onClick = { typedWindow = sets.toggled(typedWindow, set.id) },
                            label = { Text(set.name) })
                    }
                }
            }
            // Picked sets are the window; typed hours are for when none is.
            if (picked.isEmpty()) {
                OutlinedTextField(typedWindow, { typedWindow = it }, label = { Text("Window (mon,tue 18:00-07:00)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            OutlinedTextField(typedStart, { typedStart = it }, label = { Text("Not before (2027-01-04 18:00)") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            if (problem) {
                Text("Check the window and date.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
            }
            TextButton(onClick = {
                if (runCatching { RoutineEdit.new("check", typedWindow, typedStart) }.isFailure) {
                    problem = true
                } else {
                    onSave(typedWindow, typedStart)
                    editing = false
                }
            }) { Text("Save") }
        }
    }
}
