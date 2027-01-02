package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import com.lifeops.briefing.durationWords
import kotlin.math.roundToLong

private const val STEP = 5 * 60_000L

/**
 * How much of a task is done: tap the time to type it, or drag the bar. [onSet]'s
 * `full` says the time was raised to all of it.
 */
@Composable
fun ProgressCard(spent: Long, total: Long, onSet: (millis: Long, full: Boolean) -> Unit) {
    fun set(millis: Long) = onSet(millis, millis >= total && millis > spent)
    var dragged by remember(spent) { mutableStateOf<Float?>(null) }
    var typing by remember { mutableStateOf(false) }
    val whole = maxOf(total, spent, STEP)
    val shown = dragged?.let { millisAt(it, whole) } ?: spent
    FormCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(FormIcons.Ruler, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("I've completed", Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
            TextButton(onClick = { typing = true }) { Text(if (shown < 60_000) "0 min" else durationWords(shown)) }
            Text("/ ${durationWords(total)}", style = MaterialTheme.typography.bodyLarge)
        }
        Column {
            Slider(
                dragged ?: (spent.toFloat() / whole), { dragged = it }, Modifier.fillMaxWidth(),
                // Saved when the finger lifts, not at every pixel on the way.
                onValueChangeFinished = { dragged?.let { set(millisAt(it, whole)) } },
                // The theme's default left the empty part as bright as the done part.
                colors = SliderDefaults.colors(inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant),
            )
        }
    }
    if (typing) DurationDialog(spent / 60_000, { typing = false }) {
        typing = false
        set(it * 60_000)
    }
}

/** To the nearest five minutes, and all of it at the end of the bar. */
private fun millisAt(fraction: Float, whole: Long): Long =
    if (fraction >= 0.999f) whole else ((fraction * whole).toDouble() / STEP).roundToLong() * STEP
