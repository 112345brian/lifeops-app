package com.lifeops.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import com.lifeops.briefing.sync.RoutineEdit

/** One routine's window and start date, changed here and applied on the phone. */
@Composable
internal fun RoutineWindowRow(
    title: String, window: String, notBefore: String, onSave: (String, String) -> Unit,
) {
    var editing by remember { mutableStateOf(false) }
    var typedWindow by remember(window, editing) { mutableStateOf(window) }
    var typedStart by remember(notBefore, editing) { mutableStateOf(notBefore) }
    var problem by remember(editing) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(listOf(window.ifBlank { "Any time" }, notBefore.replace('T', ' ')).filter { it.isNotBlank() }
                    .joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { editing = !editing }) { Text(if (editing) "Cancel" else "Edit") }
        }
        if (editing) {
            OutlinedTextField(typedWindow, { typedWindow = it }, label = { Text("Window (mon,tue 18:00-07:00)") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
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
