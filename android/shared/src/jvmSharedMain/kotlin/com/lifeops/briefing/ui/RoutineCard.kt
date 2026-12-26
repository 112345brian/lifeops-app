package com.lifeops.briefing.ui

import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.material3.CardDefaults
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.RoutineStatus
import com.lifeops.briefing.severityDotColor
import com.lifeops.briefing.status

/**
 * One routine's card: a due/not-due status dot, a human-readable cadence
 * phrase, and a progress indicator -- the "glanceable status" language real
 * habit-tracking apps (Streaks, Loop Habit Tracker, Habitify) use instead of
 * printing raw cadence parameters as text. See this task's design-research
 * brief for the specific apps/patterns this is modeled on.
 */
@Composable
fun RoutineCard(
    title: String,
    cadence: String,
    timesPerWindow: Int,
    perDays: Int,
    status: RoutineStatus?,
    onEdit: (() -> Unit)? = null,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(CardDefaults.shape)
            .then(if (onEdit != null) Modifier.clickable(onClickLabel = "Edit", onClick = onEdit) else Modifier),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // The status dot is the single glance-first signal this
                // redesign is built around -- everything else in the card is
                // supporting detail read only on a second look. Reusing
                // severityDotColor's existing "fucked"/"ok" buckets (the
                // same ones AttentionScreen's dots use) rather than
                // inventing a third color for this screen keeps "red = due,
                // needs you" consistent across the whole app instead of
                // introducing a second color language for the same concept.
                // "risk" (amber) is intentionally unused here: due/not-due
                // is a hard binary for a routine (unlike an AttentionReason,
                // which has real graduated severity), so a two-color signal
                // is more honest than manufacturing a third bucket.
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .background(
                            color = severityDotColor(if (status?.due == true) "fucked" else "ok"),
                            shape = CircleShape,
                        ),
                )
                Spacer(Modifier.width(8.dp))
                Text(text = title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (status?.due == true) "$cadence · Due" else cadence,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            when (status) {
                is RoutineStatus.Window -> {
                    // Progress-toward-target as a fraction of the current
                    // window, not the raw target as text -- the exact
                    // pattern Loop Habit Tracker's mini progress bar and
                    // this task's design research both call out for
                    // flexible-cadence routines ("2/4 this week" beats
                    // printing "target=4").
                    val target = timesPerWindow.coerceAtLeast(1)
                    LinearProgressIndicator(
                        progress = { (status.timesThisWindow.toFloat() / target).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                        color = severityDotColor(if (status.due) "fucked" else "ok"),
                        gapSize = 0.dp,
                        drawStopIndicator = {},
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "${status.timesThisWindow}/${timesPerWindow} this window",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                is RoutineStatus.SinceLast -> {
                    val daysSince = status.daysSinceLast
                    if (daysSince != null) {
                        // Elapsed fraction of the cooldown window -- e.g.
                        // 5 of 7 days since last completion reads as
                        // "mostly through the window" even before it flips
                        // to due, matching the same "progress toward the
                        // next reset" language the Window branch above uses.
                        LinearProgressIndicator(
                            progress = { (daysSince.toFloat() / perDays.coerceAtLeast(1)).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                            color = severityDotColor(if (status.due) "fucked" else "ok"),
                            gapSize = 0.dp,
                            drawStopIndicator = {},
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                    Text(
                        text = if (daysSince == null) "Not logged yet" else "${daysSince}d ago",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                null -> {
                    // Status hasn't loaded yet (first composition, before
                    // LaunchedEffect's query returns) -- render the card
                    // without a progress row rather than a misleading
                    // "not due" default.
                }
            }
        }
    }
}
