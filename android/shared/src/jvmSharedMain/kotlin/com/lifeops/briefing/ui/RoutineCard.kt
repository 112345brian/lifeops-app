package com.lifeops.briefing.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lifeops.briefing.RoutineFlag
import com.lifeops.briefing.RoutineStatus
import com.lifeops.briefing.routineSummary
import com.lifeops.briefing.withRule
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/** A flagged card. Swipe right when done, left to skip; tap to edit. */
@Composable
fun RoutineCard(
    title: String,
    cadence: String,
    timesPerWindow: Int,
    perDays: Int,
    status: RoutineStatus?,
    onEdit: (() -> Unit)? = null,
    skipped: Boolean = false,
    /** Days it was done, for the seven-day strip of a several-times routine. */
    doneDays: Set<LocalDate> = emptySet(),
    onDone: (() -> Unit)? = null,
    onSkip: (() -> Unit)? = null,
    skippedOn: LocalDate? = null,
    today: LocalDate = LocalDate.now(),
    /** From the rule script, when it says something of its own. */
    label: String? = null,
    next: LocalDate? = null,
    /** Null for a routine that cannot be removed. */
    onDelete: (() -> Unit)? = null,
) {
    val summary = routineSummary(timesPerWindow, perDays, status, skipped, doneDays, today, skippedOn)
        .withRule(label, next, today)
    val colors = MaterialTheme.colorScheme
    val (strip, ink) = when (summary.flag) {
        RoutineFlag.LATE -> Signboard.Yellow to Signboard.Charcoal
        RoutineFlag.DUE -> colors.secondaryContainer to colors.onSecondaryContainer
        else -> colors.outlineVariant to colors.onSurface
    }
    val shape = RoundedCornerShape(6.dp)
    SwipeRow(
        shape = shape,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
        onDone = onDone,
        onSkip = onSkip,
    ) {
        Surface(shape = shape, color = colors.surfaceContainer) {
            Column(
                Modifier.fillMaxWidth()
                    .then(if (onEdit != null) Modifier.clickable(onClickLabel = "Edit $title", onClick = onEdit) else Modifier),
            ) {
                Row(
                    Modifier.fillMaxWidth().background(strip).padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(if (status == null) "Loading" else summary.label, color = ink, fontWeight = FontWeight.Black, fontSize = 13.sp)
                    Text(summary.aside, color = ink, fontWeight = FontWeight.Black, fontSize = 13.sp)
                }
                Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 12.dp)) {
                    Text(title, fontSize = 19.sp, fontWeight = FontWeight.Black)
                    Text(summary.line, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    if (timesPerWindow > 1) {
                        Row(Modifier.fillMaxWidth().padding(top = 9.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (back in 6L downTo 0L) {
                                val day = today.minusDays(back)
                                val on = day in doneDays
                                Text(
                                    day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US),
                                    Modifier.weight(1f)
                                        .background(if (on) colors.onSurface else colors.surfaceContainer, RoundedCornerShape(4.dp))
                                        .border(2.dp, if (back == 0L) Signboard.Yellow else if (on) colors.onSurface else colors.outlineVariant, RoundedCornerShape(4.dp))
                                        .padding(vertical = 5.dp),
                                    color = if (on) colors.surface else colors.onSurface,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 12.sp,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    } else {
                        val since = (status as? RoutineStatus.SinceLast)?.daysSinceLast
                        val used = if (skipped) 0f else when (status) {
                            is RoutineStatus.Window -> status.timesThisWindow.toFloat()
                            else -> (since ?: 0).toFloat() / perDays.coerceAtLeast(1)
                        }.coerceIn(0f, 1f)
                        Box(Modifier.padding(top = 9.dp).fillMaxWidth().height(8.dp).background(colors.outlineVariant, RoundedCornerShape(4.dp))) {
                            Box(Modifier.fillMaxWidth(used).fillMaxHeight().background(colors.onSurface, RoundedCornerShape(4.dp)))
                        }
                    }
                    if (onEdit != null || onDelete != null) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            onEdit?.let { TextButton(onClick = it) { Text("Edit") } }
                            onDelete?.let { TextButton(onClick = it) { Text("Delete", color = colors.error) } }
                        }
                    }
                }
            }
        }
    }
}
