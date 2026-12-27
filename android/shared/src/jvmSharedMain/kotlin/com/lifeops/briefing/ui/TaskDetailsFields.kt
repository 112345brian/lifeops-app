package com.lifeops.briefing.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.TASK_COLOURS
import com.lifeops.briefing.TaskDetails
import com.lifeops.briefing.colourArgb

private val BUFFERS = listOf(0 to "None", 15 to "15 min", 30 to "30 min", 60 to "1 h")

/** Location, notes, colour and buffers in a task's form. */
@Composable
fun TaskDetailsFields(value: TaskDetails, onChange: (TaskDetails) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(value.location.orEmpty(), { onChange(value.copy(location = it)) },
            label = { Text("Location") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value.notes.orEmpty(), { onChange(value.copy(notes = it)) },
            label = { Text("Notes") }, minLines = 2, maxLines = 8, modifier = Modifier.fillMaxWidth())
        Text("Colour", style = MaterialTheme.typography.labelLarge)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = value.colour == null, onClick = { onChange(value.copy(colour = null)) },
                label = { Text("None") })
            TASK_COLOURS.forEach { (name, hex) ->
                FilterChip(selected = value.colour.equals(hex, ignoreCase = true),
                    onClick = { onChange(value.copy(colour = hex)) },
                    leadingIcon = { ColourMark(hex) }, label = { Text(name) })
            }
        }
        BufferChoice("Buffer before", value.bufferBeforeMinutes) { onChange(value.copy(bufferBeforeMinutes = it)) }
        BufferChoice("Buffer after", value.bufferAfterMinutes) { onChange(value.copy(bufferAfterMinutes = it)) }
    }
}

@Composable
private fun BufferChoice(label: String, selected: Int, onPick: (Int) -> Unit) {
    Text(label, style = MaterialTheme.typography.labelLarge)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // An imported length outside the usual ones is shown too.
        val options = if (BUFFERS.any { it.first == selected }) BUFFERS else BUFFERS + (selected to "$selected min")
        options.forEach { (minutes, text) ->
            FilterChip(selected = selected == minutes, onClick = { onPick(minutes) }, label = { Text(text) })
        }
    }
}

@Composable
private fun ColourMark(colour: String) {
    colourArgb(colour)?.let { Box(Modifier.width(12.dp).height(12.dp).background(Color(it))) }
}

/** A task's colour, location and notes on its card. */
@Composable
fun TaskDetailsSummary(colour: String?, location: String?, notes: String?) {
    colourArgb(colour)?.let { Box(Modifier.width(48.dp).height(4.dp).background(Color(it))) }
    location?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    notes?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 3) }
}
