package com.lifeops.briefing.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.*
import com.lifeops.briefing.data.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Live phone and desktop data in the same Signboard hierarchy. */
@Composable
fun TodaySummary(
    briefing: BriefingState,
    nextTasks: NextTasksState,
    loading: Boolean = false,
    notice: String? = null,
    emptyTasksText: String = "Nothing outstanding.",
    completingTaskId: String? = null,
    onComplete: ((String) -> Unit)? = null,
    wide: Boolean = false,
) {
    BoxWithConstraints {
    val useColumns = wide && maxWidth >= 760.dp
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(6.dp)) {
            Column(Modifier.fillMaxWidth().padding(18.dp)) {
                Text(LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE d MMMM")), style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(12.dp))
                StatusHeader(briefing.attentionState, briefing.attentionLabel, briefing.attentionHeadline ?: briefing.text, notice)
                briefing.reasons.forEach { reason ->
                    HorizontalDivider(Modifier.padding(top = 12.dp, bottom = 8.dp), thickness = 2.dp, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text(reason.title ?: reason.domain, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                    reason.recommendedAction?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        if (loading) CircularProgressIndicator(Modifier.size(24.dp))
        if (useColumns) {
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Column(Modifier.weight(1.4f)) { ScheduleBoard(nextTasks, completingTaskId, onComplete, emptyTasksText) }
                Column(Modifier.weight(1f)) { SummaryInstruments(briefing) }
            }
        } else {
            ScheduleBoard(nextTasks, completingTaskId, onComplete, emptyTasksText)
            SummaryInstruments(briefing)
        }
    }
}
}

@Composable
private fun ScheduleBoard(nextTasks: NextTasksState, completingTaskId: String?, onComplete: ((String) -> Unit)?, emptyText: String) {
    SectionLabel("Today")
    Surface(color = Signboard.Charcoal, contentColor = Signboard.BoardInk, shape = RoundedCornerShape(6.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
            nextTasks.events.forEach { EventRow(it) }
            nextTasks.tasks.forEach { task -> TaskRow(task, task.id == completingTaskId, onComplete?.let { { it(task.id) } }) }
            if (nextTasks.tasks.isEmpty()) Text(emptyText, Modifier.padding(vertical = 16.dp), color = Signboard.BoardMuted, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun SummaryInstruments(briefing: BriefingState) {
    val money = briefing.discretionaryDollars ?: briefing.discretionaryCurrentDollars
    val gym = briefing.gymLast7d
    val target = briefing.gymTarget
    if (money != null || (gym != null && target != null)) {
        Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val half = Modifier.weight(1f).fillMaxHeight()
            if (money != null) StatCard(moneyStatPresentation(money,
                briefing.reasons.firstOrNull { it.domain == "money" }?.severity ?: "ok",
                briefing.discretionaryTodayDollars, briefing.discretionaryCurrentDollars), "ok", half)
            if (gym != null && target != null) StatCard(gymFallbackStatPresentation(gym, target), "ok", half)
        }
        Spacer(Modifier.height(16.dp))
    }
    if (briefing.notableEvents.isNotEmpty()) {
        SectionLabel("Coming up")
        briefing.notableEvents.forEach { NotableEventRow(it) }
    }
}

@Composable
fun StatusHeader(attentionState: String?, attentionLabel: String?, headline: String?, notice: String? = null) {
    Text(attentionLabel ?: "Today", style = MaterialTheme.typography.headlineLarge,
        modifier = Modifier.semantics { heading() })
    Spacer(Modifier.height(8.dp))
    Text(notice ?: headline?.takeIf { it.isNotBlank() } ?: "You are clear. Follow the next scheduled move.",
        style = MaterialTheme.typography.bodyLarge)
}

@Composable
fun SectionLabel(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(bottom = 10.dp).semantics { heading() })
}

@Composable
fun EventRow(event: TodayEvent) {
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(event.start?.let { whenLabel(it) } ?: "All day", modifier = Modifier.widthIn(min = 72.dp).padding(end = 12.dp),
            color = Signboard.Yellow, style = MaterialTheme.typography.labelMedium)
        Text(event.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
    }
    HorizontalDivider(color = Signboard.BoardLine)
}

@Composable
fun NotableEventRow(event: NotableEvent) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Column(Modifier.widthIn(min = 74.dp).padding(end = 12.dp)) {
            Text(notableEventDay(event), style = MaterialTheme.typography.labelMedium)
            notableEventTime(event)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Text(event.title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
    }
    HorizontalDivider(thickness = 2.dp)
}

@Composable
fun StatCard(stat: SoloStatPresentation, severity: String, modifier: Modifier = Modifier.fillMaxWidth()) {
    Surface(modifier = modifier, color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer, shape = RoundedCornerShape(6.dp)) {
        Column(Modifier.padding(14.dp)) {
            Text(stat.label, style = MaterialTheme.typography.labelMedium)
            Text(stat.value, style = MaterialTheme.typography.headlineLarge, modifier = Modifier.padding(vertical = 6.dp))
            Text(stat.status, style = MaterialTheme.typography.labelMedium)
            stat.secondary?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
fun TaskRow(task: NextTask, completing: Boolean, onComplete: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = completing, enabled = !completing && onComplete != null,
            role = Role.Checkbox, onValueChange = { onComplete?.invoke() }).heightIn(min = 56.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(task.start?.let { whenLabel(it) } ?: "Next", Modifier.widthIn(min = 72.dp).padding(end = 12.dp),
            style = MaterialTheme.typography.labelMedium, color = Signboard.Yellow)
        Text(task.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
        Checkbox(checked = completing, enabled = !completing && onComplete != null, onCheckedChange = null,
            colors = CheckboxDefaults.colors(checkedColor = Signboard.Yellow, uncheckedColor = Signboard.BoardMuted,
                checkmarkColor = Signboard.Charcoal, disabledUncheckedColor = Signboard.BoardMuted))
    }
    HorizontalDivider(color = Signboard.BoardLine)
}

@Composable
fun DotLabel(color: Color, text: String, style: TextStyle, modifier: Modifier = Modifier,
    dotSize: Dp = 10.dp, fontWeight: FontWeight? = null, textColor: Color = Color.Unspecified) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(dotSize).background(color, CircleShape))
        Text(text, style = style, fontWeight = fontWeight, color = textColor, modifier = Modifier.padding(start = 8.dp))
    }
}

