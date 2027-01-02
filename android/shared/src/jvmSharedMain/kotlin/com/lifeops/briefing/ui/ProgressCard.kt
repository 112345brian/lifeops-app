package com.lifeops.briefing.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.durationWords
import com.lifeops.briefing.scheduling.Pace
import com.lifeops.briefing.scheduling.paceWords
import kotlin.math.roundToLong
import java.time.Duration
import java.time.LocalDate

private const val STEP = 5 * 60_000L

/**
 * How much of a task is done: tap the time to type it, or drag the bar. [onSet]'s
 * `full` says the time was raised to all of it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProgressCard(spent: Long, total: Long, pace: Pace? = null, onSet: (millis: Long, full: Boolean) -> Unit) {
    fun set(millis: Long) = onSet(millis, millis >= total && millis > spent)
    var dragged by remember(spent) { mutableStateOf<Float?>(null) }
    var typing by remember { mutableStateOf(false) }
    val whole = maxOf(total, spent, STEP)
    val shown = dragged?.let { millisAt(it, whole) } ?: spent
    SettingCard(FormIcons.Ruler) {
        SentenceRow("I've completed") {
            ValueButton(if (shown < 60_000) "0 min" else durationWords(shown)) { typing = true }
            Text("/ ${durationWords(total)}", Modifier.align(Alignment.CenterVertically).padding(start = 4.dp))
        }
        Slider(
            dragged ?: (spent.toFloat() / whole), { dragged = it }, Modifier.fillMaxWidth().padding(bottom = 4.dp),
            // Saved when the finger lifts, not at every pixel on the way.
            onValueChangeFinished = { dragged?.let { set(millisAt(it, whole)) } },
            thumb = { Box(Modifier.size(18.dp).background(MaterialTheme.colorScheme.primary, CircleShape)) },
            track = {
                val done = it.value.coerceIn(0f, 1f)
                Box(Modifier.fillMaxWidth().height(10.dp).background(MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(3.dp))) {
                    Box(Modifier.fillMaxWidth(done).fillMaxHeight().background(MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp)))
                }
            },
        )
        pace?.let {
            val behind = it.behind > Duration.ZERO
            Text(
                paceWords(it, LocalDate.now()), Modifier.padding(bottom = 8.dp),
                color = if (behind) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium, fontWeight = if (behind) FontWeight.Bold else null,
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
