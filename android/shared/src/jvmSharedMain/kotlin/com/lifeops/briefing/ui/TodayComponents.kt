package com.lifeops.briefing.ui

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

            // Money and gym: mirror BriefingWidget.kt's own solo-tile
            // presentation logic (moneyStatPresentation/
            // gymFallbackStatPresentation) rather than re-deriving the
            // label/value/status text here, so the in-app screen can never
            // drift from what the widget already shows for the exact same
            // BriefingState fields. Status DOT color still comes from
            // severityDotColor keyed off attention.compute()'s per-domain
            // reasons (not the widget's own bespoke accent colors), per this
            // screen's existing convention (StatusHeader/ReasonRow in
            // AttentionScreen.kt both do the same) -- the widget's accent
            // set is a Glance-specific choice, not the app-wide severity
            // language this screen otherwise speaks.
            if (briefing.discretionaryDollars != null || briefing.discretionaryCurrentDollars != null) {
                SectionLabel("Money")
                val severity = briefing.reasons.firstOrNull { it.domain == "money" }?.severity ?: "ok"
                val stat = moneyStatPresentation(
                    dollars = briefing.discretionaryDollars ?: briefing.discretionaryCurrentDollars ?: 0,
                    severity = severity,
                    todayDollars = briefing.discretionaryTodayDollars,
                    currentDollars = briefing.discretionaryCurrentDollars,
                )
                StatCard(stat, severity)
                Spacer(Modifier.height(12.dp))
            }

            val gymLast7d = briefing.gymLast7d
            val gymTarget = briefing.gymTarget
            if (gymLast7d != null && gymTarget != null) {
                SectionLabel("Gym")
                val severity = briefing.reasons.firstOrNull { it.domain == "gym" }?.severity ?: "ok"
                val stat = gymFallbackStatPresentation(gymLast7d, gymTarget)
                StatCard(stat, severity)
                Spacer(Modifier.height(12.dp))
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
    Row {
        Surface(
            color = severityDotColor(attentionState ?: "ok"),
            shape = CircleShape,
            modifier = Modifier.size(16.dp),
        ) {}
        Spacer(Modifier.height(0.dp))
        Text(
            text = "  ${attentionLabel ?: "OK"}",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
    }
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
        text = text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 6.dp),
    )
}

@Composable
fun EventRow(event: TodayEvent) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(text = event.start?.takeLast(8) ?: "--", modifier = Modifier.padding(end = 12.dp))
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
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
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
fun StatCard(stat: SoloStatPresentation, severity: String) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row {
                Surface(
                    color = severityDotColor(severity),
                    shape = CircleShape,
                    modifier = Modifier.size(10.dp).clip(CircleShape),
                ) {}
                Text(
                    text = "  ${stat.label} · ${stat.status}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(text = stat.value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            stat.secondary?.let {
                Text(text = it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun TaskRow(task: NextTask, completing: Boolean, onComplete: (() -> Unit)?) {
    // Derived, not remembered: showing checked is purely a transient
    // "in flight" indicator while completing == true. If the completion
    // fails, TodayScreen resets completing to null (in a finally block) and
    // this correctly reverts to unchecked, instead of a permanently-latched
    // local `true` that survived a failed call with no way back.
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Checkbox(
            checked = completing,
            enabled = !completing && onComplete != null,
            onCheckedChange = { onComplete?.invoke() },
        )
        Column {
            Text(text = task.title)
            task.start?.let {
                Text(text = it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
