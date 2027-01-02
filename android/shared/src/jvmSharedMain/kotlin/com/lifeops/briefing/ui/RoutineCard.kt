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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lifeops.briefing.RoutineFlag
import com.lifeops.briefing.RoutineStatus
import com.lifeops.briefing.doneText
import com.lifeops.briefing.dueHeading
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
    /** Offered on a skipped card. */
    onUnskip: (() -> Unit)? = null,
    skippedOn: LocalDate? = null,
    today: LocalDate = LocalDate.now(),
    /** From the rule script, when it says something of its own. */
    label: String? = null,
    next: LocalDate? = null,
    /** Moves the last completion from one day to another; null where it cannot be. */
    onMove: ((from: LocalDate, to: LocalDate) -> Unit)? = null,
    /** Ticks or unticks one day of the seven-day strip; null where it is only shown. */
    onToggleDay: ((day: LocalDate, done: Boolean) -> Unit)? = null,
) {
    val summary = routineSummary(timesPerWindow, perDays, status, skipped, doneDays, today, skippedOn)
        .withRule(label, next, today)
    val lastDone = doneDays.maxOrNull()
    val done = lastDone?.let { doneText(it, today) }
    var moving by remember { mutableStateOf<LocalDate?>(null) }
    moving?.let { from -> MoveDayDialog(from, today, { onMove?.invoke(from, it) }) { moving = null } }
    val move = if (onMove != null && lastDone != null) {
        Modifier.clickable(onClickLabel = "Move to another day") { moving = lastDone }
    } else Modifier
    val headed = status != null && done != null && summary.label == done
    val heading = if (label == null && summary.flag == RoutineFlag.DUE) dueHeading(status, perDays) else summary.label
    val colors = MaterialTheme.colorScheme
    val (strip, ink) = when (summary.flag) {
        RoutineFlag.LATE -> Signboard.Yellow to Signboard.Charcoal
        RoutineFlag.DUE -> Signboard.Blue to Color.White
        else -> colors.outlineVariant to colors.onSurface
    }
    val shape = RoundedCornerShape(6.dp)
    SwipeRow(
        shape = shape,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
        onDone = onDone,
        onSkip = onSkip.takeUnless { skipped },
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
                    Text(if (status == null) "Loading" else heading, if (headed) move else Modifier,
                        color = ink, fontWeight = FontWeight.Black, fontSize = 13.sp,
                        textDecoration = TextDecoration.Underline.takeIf { headed && onMove != null })
                    Text(summary.aside, color = ink, fontWeight = FontWeight.Black, fontSize = 13.sp)
                }
                Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(title, fontSize = 19.sp, fontWeight = FontWeight.Black)
                            Text(summary.line, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                        if (skipped && onUnskip != null) {
                            androidx.compose.material3.TextButton(onClick = onUnskip) { Text("Unskip") }
                        }
                        // With a tappable strip, today's box is the tick.
                        if (onDone != null && !(timesPerWindow > 1 && onToggleDay != null)) {
                            val doneToday = summary.flag == RoutineFlag.DONE
                            // Already done today: a second tap would log it twice.
                            RoundCheck(doneToday, colors.onSurface, "Done: $title", enabled = !doneToday, onClick = onDone)
                        }
                        // The swipe, where it can be seen. Done for the day has nothing left to skip.
                        if (onSkip != null && !skipped && summary.flag != RoutineFlag.DONE) CardMenu(title, onSkip)
                    }
                    if (done != null && !headed) {
                        Text(done, move.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.ExtraBold,
                            textDecoration = TextDecoration.Underline.takeIf { onMove != null })
                    }
                    if (timesPerWindow > 1) {
                        Caption(if (onToggleDay == null) "Filled days were done, last 7 days" else "Last 7 days. Tap a circle to tick or untick that day")
                        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (back in 6L downTo 0L) {
                                val day = today.minusDays(back)
                                val on = day in doneDays
                                val name = day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)
                                if (onToggleDay != null) {
                                    // Marking done is a circle everywhere; today's name is the marked one.
                                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(
                                            name,
                                            if (back == 0L) Modifier.background(Signboard.Yellow, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp) else Modifier,
                                            color = if (back == 0L) Signboard.Charcoal else colors.onSurface,
                                            fontWeight = FontWeight.ExtraBold,
                                            fontSize = 12.sp,
                                        )
                                        RoundCheck(on, colors.onSurface, name + if (on) ", done" else ", not done", enabled = true, target = 44.dp) {
                                            onToggleDay(day, !on)
                                        }
                                    }
                                } else Text(
                                    name,
                                    Modifier.weight(1f)
                                        .semantics { contentDescription = name + if (on) ", done" else ", not done" }
                                        .background(if (on) colors.onSurface else colors.surfaceContainer, RoundedCornerShape(4.dp))
                                        .border(2.dp, if (back == 0L) Signboard.Yellow else if (on) colors.onSurface else colors.outlineVariant, RoundedCornerShape(4.dp))
                                        .heightIn(min = 48.dp).wrapContentHeight(),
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
                        barLabel(status, skipped, perDays)?.let { Caption(it) }
                        Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(8.dp).background(colors.outlineVariant, RoundedCornerShape(4.dp))) {
                            Box(Modifier.fillMaxWidth(used).fillMaxHeight().background(colors.onSurface, RoundedCornerShape(4.dp)))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CardMenu(title: String, onSkip: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, Modifier.semantics { contentDescription = "More options: $title" }) {
            Text("⋮")
        }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Skip") }, onClick = { open = false; onSkip() })
        }
    }
}

@Composable
private fun Caption(text: String) {
    Text(text, Modifier.padding(top = 9.dp), style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** What the progress bar is measuring. */
private fun barLabel(status: RoutineStatus?, skipped: Boolean, perDays: Int): String? {
    val days = if (perDays == 1) "day" else "$perDays days"
    return when {
        status == null -> null
        skipped -> "Skipped, nothing counted"
        status is RoutineStatus.Window -> "Done in the last $days"
        else -> (status as RoutineStatus.SinceLast).daysSinceLast
            ?.let { "$it of $perDays ${if (perDays == 1) "day" else "days"} since last done" } ?: "Not done yet"
    }
}
