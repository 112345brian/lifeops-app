package com.lifeops.briefing.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lifeops.briefing.data.AttentionReason
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.formatMoney
import com.lifeops.briefing.moneyAge
import com.lifeops.briefing.notableEventDay
import com.lifeops.briefing.notableEventTime
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A routine as one line of Today's list. */
data class RoutineLane(val id: String, val title: String, val state: String, val onDone: (() -> Unit)? = null, val onSkip: (() -> Unit)? = null)

/** What swiping an attention reason does; null actions are not offered. */
data class ReasonSwipe(val onDone: (() -> Unit)? = null, val onSkip: (() -> Unit)? = null)

/** The sign's background, so a phone can continue it under the status bar. */
@Composable
fun signColor(): Color = MaterialTheme.colorScheme.primaryContainer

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
    routines: List<RoutineLane> = emptyList(),
    reasonSwipe: (AttentionReason) -> ReasonSwipe = { ReasonSwipe() },
    footer: String? = null,
    /** Sentences to act on: social, meal, alerts and the rule script's. */
    nudges: List<String> = emptyList(),
) {
    BoxWithConstraints {
        val columns = wide && maxWidth >= 760.dp
        Column {
            AttentionSign(briefing, nextTasks, notice, reasonSwipe)
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (columns) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Column(Modifier.weight(1.35f)) { Board(nextTasks, completingTaskId, onComplete, emptyTasksText) }
                    Column(Modifier.weight(1f)) {
                        Gates(briefing)
                        Lanes(routines, briefing, nudges)
                    }
                }
            } else {
                Board(nextTasks, completingTaskId, onComplete, emptyTasksText)
                Gates(briefing)
                Lanes(routines, briefing, nudges)
            }
            footer?.let {
                Text(it, Modifier.padding(16.dp, 12.dp, 16.dp, 6.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun headline(count: Int): String = when (count) {
    0 -> "Nothing needs you"
    1 -> "One thing needs you"
    2 -> "Two things need you"
    3 -> "Three things need you"
    else -> "$count things need you"
}

/** The yellow sign: the date, how many things need you, and each one. */
@Composable
private fun AttentionSign(
    briefing: BriefingState,
    nextTasks: NextTasksState,
    notice: String?,
    swipe: (AttentionReason) -> ReasonSwipe,
) {
    val ink = MaterialTheme.colorScheme.onPrimaryContainer
    Surface(color = signColor(), contentColor = ink) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.US)), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text(LocalTime.now().format(DateTimeFormatter.ofPattern("H:mm")), fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
            Text(
                if (notice != null) "Not synced yet" else headline(briefing.reasons.size),
                Modifier.padding(top = 16.dp, bottom = 12.dp).semantics { heading() },
                fontSize = 34.sp,
                lineHeight = 36.sp,
                fontWeight = FontWeight.Black,
            )
            fun rule() = Modifier.fillMaxWidth()
            if (notice != null || briefing.reasons.isEmpty()) {
                HorizontalDivider(rule(), thickness = 3.dp, color = ink)
                Text(notice ?: nextUp(nextTasks), Modifier.padding(vertical = 12.dp), fontWeight = FontWeight.Bold)
            } else {
                // Keyed rows here and below: a swipe belongs to its item, not to
                // whatever moves into that position when the list changes.
                briefing.reasons.forEach { reason ->
                    key(reason.domain, reason.title) {
                        HorizontalDivider(rule(), thickness = 3.dp, color = ink)
                        val actions = swipe(reason)
                        SwipeRow(onDone = actions.onDone, onSkip = actions.onSkip) {
                            Column(Modifier.fillMaxWidth().background(signColor()).padding(vertical = 10.dp)) {
                                Text(reason.title ?: reason.domain.replaceFirstChar { it.uppercase() }, fontSize = 16.sp, lineHeight = 19.sp, fontWeight = FontWeight.ExtraBold)
                                reason.recommendedAction?.let { Text(it, fontSize = 12.5.sp) }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun nextUp(state: NextTasksState): String {
    val next = state.events.firstOrNull { it.start != null }?.let { it.title to it.start }
        ?: state.tasks.firstOrNull()?.let { it.title to it.start }
        ?: return "You are clear."
    return "Next up: ${next.first}" + (next.second?.let { " at ${boardTime(it)}" } ?: "") + "."
}

/** "10:00" today, "Sat" another day, "Next" with no time. */
private fun boardTime(start: String?): String {
    if (start == null) return "Next"
    val at = runCatching { LocalDateTime.parse(start.take(19)) }.getOrNull() ?: return "Next"
    return at.format(DateTimeFormatter.ofPattern(if (at.toLocalDate() == LocalDate.now()) "H:mm" else "EEE", Locale.US))
}

@Composable
private fun darkTheme() = MaterialTheme.colorScheme.background.luminance() < 0.5f

/** The departure board: today's events and tasks, soonest first. */
@Composable
private fun Board(state: NextTasksState, completingTaskId: String?, onComplete: ((String) -> Unit)?, emptyText: String) {
    SectionLabel("Today")
    val board = if (darkTheme()) MaterialTheme.colorScheme.surfaceContainer else Signboard.Charcoal
    Surface(Modifier.padding(horizontal = 10.dp), color = board, contentColor = Signboard.BoardInk, shape = RoundedCornerShape(6.dp)) {
        Column(Modifier.fillMaxWidth()) {
            val rows = state.events.map { Triple(it.start, it.title, null as String?) } +
                state.tasks.map { Triple(it.start, it.title, it.id as String?) }
            rows.sortedBy { it.first ?: "~" }.forEachIndexed { index, (start, title, taskId) ->
                key(taskId ?: "$start $title") {
                    if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 1.dp, color = Signboard.BoardLine)
                    val busy = taskId != null && taskId == completingTaskId
                    val complete = if (taskId != null && onComplete != null && !busy) ({ onComplete(taskId) }) else null
                    SwipeRow(onDone = complete) {
                        Row(
                            Modifier.fillMaxWidth().background(board)
                                .then(if (taskId != null) Modifier.toggleable(value = busy, enabled = complete != null, role = Role.Checkbox, onValueChange = { complete?.invoke() }) else Modifier)
                                .heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(if (taskId == null && start == null) "All day" else boardTime(start), Modifier.width(52.dp), color = Signboard.Yellow, fontWeight = FontWeight.ExtraBold)
                            Column(Modifier.weight(1f)) {
                                Text(title, fontWeight = FontWeight.Bold, textDecoration = if (busy) TextDecoration.LineThrough else null)
                                Text(if (taskId == null) "Event" else "Task", color = Signboard.BoardMuted, fontSize = 12.sp)
                            }
                            if (taskId != null) TickBox(busy, Signboard.BoardInk)
                        }
                    }
                }
            }
            if (rows.isEmpty()) Text(emptyText, Modifier.padding(12.dp), color = Signboard.BoardMuted, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** The mockup's square tick box. The row around it carries the click. */
@Composable
fun TickBox(checked: Boolean, ink: Color) {
    Box(
        Modifier.size(28.dp)
            .background(if (checked) Signboard.Yellow else Color.Transparent, RoundedCornerShape(4.dp))
            .border(3.dp, if (checked) Signboard.Yellow else ink, RoundedCornerShape(4.dp)),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) Text("✓", color = Signboard.Charcoal, fontWeight = FontWeight.Black)
    }
}

/** The blue panels for money and gym. */
@Composable
private fun Gates(briefing: BriefingState) {
    val money = briefing.discretionaryDollars ?: briefing.discretionaryCurrentDollars
    val gym = briefing.gymLast7d
    val target = briefing.gymTarget
    if (money == null && (gym == null || target == null)) return
    Row(
        Modifier.padding(start = 10.dp, end = 10.dp, top = 12.dp).height(IntrinsicSize.Max),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val half = Modifier.weight(1f).fillMaxHeight()
        if (money != null) {
            val today = LocalDate.now()
            val days = today.lengthOfMonth() - today.dayOfMonth + 1
            val note = if (money > 0) "${formatMoney(money / days)} a day for the $days ${if (days == 1) "day" else "days"} left" else "Nothing left this month"
            val age = briefing.moneyAsOfEpochMillis?.let { " · ${moneyAge(it, System.currentTimeMillis())} ago" }.orEmpty()
            Gate("Left to spend$age", formatMoney(money), note, half)
        }
        if (gym != null && target != null) Gate("Gym, last 7 days", "$gym/$target", if (gym >= target) "Target met" else "${target - gym} to go", half)
    }
}

@Composable
private fun Gate(label: String, value: String, note: String, modifier: Modifier) {
    Surface(modifier, color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer, shape = RoundedCornerShape(6.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(label, fontSize = 14.sp)
            Text(value, fontSize = 32.sp, lineHeight = 34.sp, fontWeight = FontWeight.Black)
            Text(note, fontSize = 12.sp, lineHeight = 16.sp)
        }
    }
}

/** Routines and the week's one-off events as ruled lines. */
@Composable
private fun Lanes(routines: List<RoutineLane>, briefing: BriefingState, nudges: List<String>) {
    if (nudges.isNotEmpty()) {
        SectionLabel("Nudges")
        nudges.forEach { Lane(it, "") }
    }
    if (routines.isNotEmpty()) {
        SectionLabel("Routines")
        routines.forEach { lane ->
            key(lane.id) { SwipeRow(onDone = lane.onDone, onSkip = lane.onSkip) { Lane(lane.title, lane.state) } }
        }
    }
    if (briefing.notableEvents.isNotEmpty()) {
        SectionLabel("Coming up")
        briefing.notableEvents.forEach { event ->
            Lane(event.title, listOfNotNull(notableEventDay(event), notableEventTime(event)).joinToString(" "))
        }
    }
}

@Composable
private fun Lane(title: String, state: String) {
    Column(Modifier.background(MaterialTheme.colorScheme.background)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), fontWeight = FontWeight.Bold)
            Text(state, fontWeight = FontWeight.SemiBold)
        }
        HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
fun SectionLabel(text: String) {
    Text(text, Modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp).semantics { heading() },
        fontSize = 18.sp, fontWeight = FontWeight.Black)
}

/** A screen's big title. */
@Composable
fun ScreenTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(start = 16.dp, end = 16.dp, top = 22.dp, bottom = 12.dp).semantics { heading() },
        fontSize = 28.sp, lineHeight = 30.sp, fontWeight = FontWeight.Black)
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
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(dotSize).background(color, CircleShape))
        Text(text, style = style, fontWeight = fontWeight, color = textColor, modifier = Modifier.padding(start = 8.dp))
    }
}
