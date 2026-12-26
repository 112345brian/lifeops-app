package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import com.lifeops.briefing.data.BriefingState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.SoloStatPresentation
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.NotableEvent
import com.lifeops.briefing.data.TodayEvent
import com.lifeops.briefing.gymFallbackStatPresentation
import com.lifeops.briefing.moneyStatPresentation
import com.lifeops.briefing.notableEventDay
import com.lifeops.briefing.notableEventTime
import com.lifeops.briefing.severityDotColor
import com.lifeops.briefing.status

/** The read-only part of the Today screen, the same on phone and desktop. */
@Composable
fun TodaySummary(
    briefing: BriefingState,
    nextTasks: NextTasksState,
    loading: Boolean = false,
    notice: String? = null,
    emptyTasksText: String = "Nothing outstanding.",
    completingTaskId: String? = null,
    /** Null shows the tasks without a way to tick them off. */
    onComplete: ((String) -> Unit)? = null,
) {
    Column {
            StatusHeader(
                attentionState = briefing.attentionState,
                attentionLabel = briefing.attentionLabel,
                headline = briefing.attentionHeadline ?: briefing.text,
                notice = notice,
            )
            Spacer(Modifier.height(16.dp))

            if (loading) {
                CircularProgressIndicator(modifier = Modifier.padding(8.dp))
            }

            if (nextTasks.events.isNotEmpty()) {
                SectionLabel("Today's events")
                nextTasks.events.forEach { EventRow(it) }
                Spacer(Modifier.height(12.dp))
            }

            if (briefing.notableEvents.isNotEmpty()) {
                SectionLabel("This week")
                briefing.notableEvents.forEach { NotableEventRow(it) }
                Spacer(Modifier.height(12.dp))
            }

            // Money and gym reuse the widget's own stat presentation so the
            // two cannot drift; the dot colour follows attention severity.
            val money = briefing.discretionaryDollars ?: briefing.discretionaryCurrentDollars
            val gymLast7d = briefing.gymLast7d
            val gymTarget = briefing.gymTarget
            if (money != null || (gymLast7d != null && gymTarget != null)) {
                fun severity(domain: String) =
                    briefing.reasons.firstOrNull { it.domain == domain }?.severity ?: "ok"
                Row(
                    modifier = Modifier.height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val half = Modifier.weight(1f).fillMaxHeight()
                    if (money != null) {
                        val stat = moneyStatPresentation(
                            dollars = money,
                            severity = severity("money"),
                            todayDollars = briefing.discretionaryTodayDollars,
                            currentDollars = briefing.discretionaryCurrentDollars,
                        )
                        StatCard(stat, severity("money"), half)
                    }
                    if (gymLast7d != null && gymTarget != null) {
                        StatCard(gymFallbackStatPresentation(gymLast7d, gymTarget), severity("gym"), half)
                    }
                }
                Spacer(Modifier.height(16.dp))
            }

            SectionLabel("Next tasks")
            if (nextTasks.tasks.isEmpty()) {
                Text(
                    text = emptyTasksText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column {
                    nextTasks.tasks.forEach { task ->
                        TaskRow(
                            task = task,
                            completing = completingTaskId == task.id,
                            onComplete = onComplete?.let { complete -> { complete(task.id) } },
                        )
                    }
                }
            }
    }
}

@Composable
fun StatusHeader(
    attentionState: String?,
    attentionLabel: String?,
    headline: String?,
    /** Replaces the headline when there is no state to show, for example before the first sync. */
    notice: String? = null,
) {
    DotLabel(
        color = severityDotColor(attentionState ?: "ok"),
        dotSize = 16.dp,
        text = attentionLabel ?: "OK",
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.semantics { heading() },
    )
    Spacer(Modifier.height(6.dp))
    Text(
        text = when {
            notice != null -> notice
            !headline.isNullOrBlank() -> headline
            else -> "You are clear. Follow the next scheduled move."
        },
        style = MaterialTheme.typography.bodyLarge,
    )
}

@Composable
fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 6.dp).semantics { heading() },
    )
}

@Composable
fun EventRow(event: TodayEvent) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(text = event.start?.let { whenLabel(it) } ?: "All day", modifier = Modifier.padding(end = 12.dp))
        Text(text = event.title, fontWeight = FontWeight.Medium)
    }
}

/**
 * One row of the "This week" section -- [NotableEvent]s from
 * `data.briefing.notableEvents` (the server's rolling next-7-days
 * infrequent-event heads-up: haircuts, one-off appointments, "movie on
 * Wednesday" -- see [NotableEvent]'s own kdoc), as opposed to [EventRow]
 * above which only ever shows TODAY's events. Day/time formatting is
 * [notableEventDay]/[notableEventTime], reused as-is from BriefingWidget.kt
 * rather than re-deriving the same date parsing here -- those two are
 * `internal` (not `private`) specifically so both the Glance widget and this
 * plain-Compose screen render the exact same "Wed"/"6:00 PM" strings for the
 * same event.
 */
@Composable
fun NotableEventRow(event: NotableEvent) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Column(modifier = Modifier.padding(end = 12.dp)) {
                Text(
                    text = notableEventDay(event),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                notableEventTime(event)?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(text = event.title, style = MaterialTheme.typography.titleMedium)
        }
    }
}

/**
 * Shared card for the Money/Gym sections -- same visual language as
 * AttentionScreen.kt's `ReasonRow` (`surfaceVariant` container, `14.dp`
 * inner padding, a [severityDotColor] dot ahead of a `labelMedium` header,
 * then a `titleMedium` headline value). [stat]'s label/value/status TEXT
 * comes from BriefingWidget.kt's own `moneyStatPresentation`/
 * `gymFallbackStatPresentation` (so this screen can't drift from the
 * widget's "safe to spend" / "3/4 this week" framing -- see
 * android/CLAUDE.md's "Money widget design" section for why that framing
 * matters over a raw balance/alert block), but the status DOT's COLOR
 * deliberately comes from [severityDotColor] fed by attention.compute()'s
 * own per-domain [severity] rather than [stat]'s bespoke Glance accent
 * colors, to stay consistent with every other severity dot on this screen. */
@Composable
fun StatCard(stat: SoloStatPresentation, severity: String, modifier: Modifier = Modifier.fillMaxWidth()) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            DotLabel(
                color = severityDotColor(severity),
                text = "${stat.label} · ${stat.status}",
                style = MaterialTheme.typography.labelMedium,
                textColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Text(text = stat.value, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            stat.secondary?.let {
                Text(text = it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun TaskRow(task: NextTask, completing: Boolean, onComplete: (() -> Unit)?) {
    // The whole row is the checkbox, so a screen reader hears the task's title
    // with its state and the target is at least 48dp tall.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = completing,
                enabled = !completing && onComplete != null,
                role = Role.Checkbox,
                onValueChange = { onComplete?.invoke() },
            )
            .heightIn(min = 48.dp)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = completing, enabled = !completing && onComplete != null, onCheckedChange = null)
        Column(modifier = Modifier.padding(start = 16.dp)) {
            Text(text = task.title, style = MaterialTheme.typography.bodyLarge)
            task.start?.let {
                Text(
                    text = whenLabel(it),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** A severity dot centred on the first line of its label. */
@Composable
fun DotLabel(
    color: Color,
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    dotSize: Dp = 10.dp,
    fontWeight: FontWeight? = null,
    textColor: Color = Color.Unspecified,
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(dotSize).background(color, CircleShape))
        Text(
            text = text,
            style = style,
            fontWeight = fontWeight,
            color = textColor,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}
