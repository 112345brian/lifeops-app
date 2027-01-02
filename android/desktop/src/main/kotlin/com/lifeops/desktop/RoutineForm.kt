package com.lifeops.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.sync.RoutineShape

/** Adds a routine, or changes [was]. Windows are set in their own list. */
@Composable
internal fun RoutineForm(was: RoutineShape?, onDismiss: () -> Unit, onSave: (RoutineShape) -> Unit) {
    var title by remember { mutableStateOf(was?.title.orEmpty()) }
    var times by remember { mutableStateOf((was?.times ?: 1).toString()) }
    var days by remember { mutableStateOf((was?.perDays ?: 7).toString()) }
    var anchor by remember { mutableStateOf(was?.anchor ?: "window") }
    var onDue by remember { mutableStateOf(was?.onDue ?: "notify") }
    val shape = RoutineShape(title, times.trim().toIntOrNull() ?: 0, days.trim().toIntOrNull() ?: 0, anchor, onDue)
    var more by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    @Composable
    fun choice(selected: Boolean, label: String, onClick: () -> Unit) =
        FilterChip(selected = selected, onClick = onClick, label = { Text(label) })

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (was == null) "New routine" else "Edit routine") },
        confirmButton = { TextButton(enabled = shape.valid, onClick = { onSave(shape.checked()) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("Title") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(focus))
                // Reads as one line: "4 times every 7 days".
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    // Since-last routines count from the last time, so times do not apply.
                    if (anchor == "window") {
                        OutlinedTextField(times, { times = it }, label = { Text("Times") },
                            singleLine = true, modifier = Modifier.width(90.dp))
                        Text("times every")
                    } else {
                        Text("Again")
                    }
                    OutlinedTextField(days, { days = it }, label = { Text("Days") }, singleLine = true,
                        modifier = Modifier.width(90.dp))
                    Text(if (anchor == "window") "days" else "days after the last time")
                }
                TextButton(onClick = { more = !more }) { Text(if (more) "Less" else "More") }
                if (more) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        choice(anchor == "window", "In any period") { anchor = "window" }
                        choice(anchor == "since_last", "Since last time") { anchor = "since_last" }
                    }
                    Text("When due", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        choice(onDue == "notify", "Notify me") { onDue = "notify" }
                        choice(onDue == "schedule_task", "Schedule a task") { onDue = "schedule_task" }
                    }
                }
            }
        },
    )
}
