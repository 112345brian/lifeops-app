package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.lifeops.briefing.ai.ASSESSMENT_MAX
import com.lifeops.briefing.ai.assessmentHolder
import com.lifeops.briefing.ai.ownAssessment
import com.lifeops.briefing.ai.withAssessment
import com.lifeops.briefing.sync.SyncTask

/**
 * The AI's assessment that applies to [task], closed until asked for. A part shows
 * its whole's, and [change] is then applied to the whole.
 */
@Composable
fun AssessmentNote(task: SyncTask, tasks: List<SyncTask>, change: (String, (SyncTask) -> SyncTask) -> Unit) {
    val holder = assessmentHolder(task, tasks) ?: return
    val text = holder.ownAssessment?.text ?: return
    var open by remember(task.id) { mutableStateOf(false) }
    var entry by remember(task.id, text) { mutableStateOf(text) }
    Column {
        TextButton(onClick = { open = !open }) {
            Text(if (holder.id == task.id) "Assessment" else "Assessment: ${holder.title}", maxLines = 1)
        }
        if (open) {
            OutlinedTextField(entry, { entry = it.take(ASSESSMENT_MAX) }, Modifier.fillMaxWidth())
            Row {
                TextButton(
                    enabled = entry.isNotBlank() && entry != text,
                    onClick = { change(holder.id) { it.withAssessment(entry) } },
                ) { Text("Save") }
                TextButton(onClick = { change(holder.id) { it.withAssessment("") } }) { Text("Clear") }
            }
        }
    }
}
