package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.lifeops.briefing.availability.dependencyChoices
import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.sync.SyncTask

/** Picks what [task] waits for, the same on phone and computer. [onChange] gets the whole new list. */
@Composable
fun WaitsFor(task: SyncTask, tasks: List<SyncTask>, onChange: (List<String>) -> Unit) {
    var open by remember(task.id) { mutableStateOf(false) }
    val choices = remember(task, tasks) { dependencyChoices(task.id, tasks) }
    if (choices.isEmpty()) return
    val chosen = dependencyIds(task.dependenciesJson)
    Box {
        TextButton(onClick = { open = true }) { Text("Waits for") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { choice ->
                DropdownMenuItem(
                    text = { Text((if (choice.id in chosen) "✓ " else "") + choice.title) },
                    onClick = {
                        open = false
                        onChange(if (choice.id in chosen) chosen - choice.id else chosen + choice.id)
                    },
                )
            }
        }
    }
}
