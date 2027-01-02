package com.lifeops.briefing.ui

import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.draw.alpha
import androidx.compose.runtime.mutableStateOf
import com.lifeops.briefing.doneText
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lifeops.briefing.board.Card
import com.lifeops.briefing.data.AttentionReason
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NotableEvent
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.gymSegments
import com.lifeops.briefing.staleMoneyAge
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What a row for something to do offers; null actions are not offered. [done] fills its check. */
data class RowActions(
    val onDone: (() -> Unit)? = null,
    val onSkip: (() -> Unit)? = null,
    val onOpen: (() -> Unit)? = null,
    val done: Boolean = false,
    /** Offered in place of skipping, on what is skipped. */
    val onUnskip: (() -> Unit)? = null,
)

/** A routine as one line of Today's list. [due] keeps the day from reading as all done. */
data class RoutineLane(
    val id: String,
    val title: String,
    val state: String,
    val actions: RowActions = RowActions(),
    val due: Boolean = false,
    /** The last completion, shown for a week so it can be moved. */
    val lastDone: LocalDate? = null,
    /** Moves that completion to another day; null where it cannot be. */
    val onMove: ((from: LocalDate, to: LocalDate) -> Unit)? = null,
)

/** Something Today cannot see, and what a tap does about it; null when it is fixed elsewhere. */
data class MissingSource(val label: String, val onFix: (() -> Unit)?)

/** The sign's background, so a phone can continue it under the status bar. */
@Composable
fun signColor(): Color = MaterialTheme.colorScheme.primaryContainer

@Composable
fun TodaySummary(
    briefing: BriefingState,
    nextTasks: NextTasksState,
    loading: Boolean = false,
    /** Non-null says "Not synced yet"; blank when there is nothing to add to that. */
    notice: String? = null,
    completingTaskId: String? = null,
    onComplete: ((String) -> Unit)? = null,
    wide: Boolean = false,
    routines: List<RoutineLane> = emptyList(),
    reasonActions: (AttentionReason) -> RowActions = { RowActions() },
    footer: String? = null,
    /** Overdue tasks too old to lead the sign, counted after what is in [briefing]; see [rankSign]. */
    oldOverdue: Int = 0,
    /** Due date and size under each task, by id; see [taskNotes]. */
    notes: Map<String, TaskNote> = emptyMap(),
    /** The model's update as markdown, already known to be current. */
    update: String? = null,
    /** The Refresh button, with its progress and errors; it draws nothing without a model key. */
    refresh: (@Composable () -> Unit)? = null,
    onOpenTask: ((String) -> Unit)? = null,
    gym: RowActions = RowActions(),
    missing: List<MissingSource> = emptyList(),
    /** Tasks in [nextTasks] that are not for today, folded away; see [laterTasks]. */
    later: Set<String> = emptySet(),
    /** Given on a day with no tasks at all: an "Add a task" row, in place of saying all is done. */
    onAddTask: (() -> Unit)? = null,
    /** Opens an event at its start, or its date when it has none; null leaves event rows inert. */
    onOpenEvent: ((String) -> Unit)? = null,
    /** What goes under the sign, in order; see [todaySections]. */
    sections: List<TodaySection> = defaultTodaySections(),
) {
    // A new update is shown; until then the page the user turned to stays.
    var page by remember(update) { mutableIntStateOf(if (update != null) 0 else 1) }
    val shownPage = if (update != null) page else 1
    // What the sign is showing large is not listed again under it.
    val lead = briefing.reasons.firstOrNull().takeIf { shownPage == 1 }
    val leadTask = lead?.taskId ?: lead?.takeIf { it.domain == "coursework" }?.title
        ?.let { title -> reasonTaskId(title, nextTasks.tasks.map { it.id to it.title }) }
    val listed = nextTasks.copy(
        tasks = nextTasks.tasks.filterNot { it.id == leadTask },
        events = nextTasks.events.filterNot { lead?.domain == "event" && it.title == lead.title },
    )
    val caughtUp = allCaughtUp(loading, notice, missing, briefing, routines)
    // The gym tile already says what the gym routine's row would.
    val gymTiled = briefing.gymLast7d != null && briefing.gymTarget != null &&
        sections.any { section -> section is TodaySection.Tiles && section.tiles.any { it.kind == TileKind.GYM } }
    val today = LocalDate.now()
    val shown: @Composable (TodaySection) -> Unit = { section ->
        when (section) {
            is TodaySection.Agenda -> {
                Board(section.title, listed, later, notes, completingTaskId, onComplete, onOpenTask, caughtUp,
                    onAddTask, onOpenEvent)
                missing.forEach { MissingRow(it) }
            }
            is TodaySection.Tasks -> {
                SectionLabel(section.title)
                Departures(section.rows.filterNot { it.id == leadTask }.map { Triple(it.start, it.title, it.id as String?) },
                    notes, completingTaskId, onComplete, onOpenTask)
            }
            is TodaySection.Tiles -> Gates(section.tiles, briefing, gym)
            is TodaySection.Routines ->
                Routines(section.title, routineRows(section.filter, routines, today, gymTiled))
            is TodaySection.ComingUp ->
                ComingUp(section.title, briefing.notableEvents.take(section.count), onOpenEvent)
            is TodaySection.Cards -> section.cards.forEach { BlockCard(it) }
        }
    }
    BoxWithConstraints {
        // A second column only when there is something to put in it.
        val (main, side) = sections.partition { it.inMainColumn }
        val aside = side.any { section ->
            when (section) {
                is TodaySection.Tiles -> section.tiles.any { tile ->
                    when (tile.kind) {
                        TileKind.MONEY -> briefing.discretionaryDollars != null || briefing.discretionaryCurrentDollars != null
                        TileKind.GYM -> briefing.gymLast7d != null && briefing.gymTarget != null
                    }
                }
                is TodaySection.Routines -> routineRows(section.filter, routines, today, gymTiled).isNotEmpty()
                is TodaySection.ComingUp -> briefing.notableEvents.isNotEmpty()
                else -> false
            }
        }
        val columns = wide && aside && maxWidth >= 760.dp
        // What cannot be seen is said under the day's list, or first when that list is off.
        val noList = sections.none { it is TodaySection.Agenda }
        Column {
            AttentionSign(briefing, oldOverdue, nextTasks, loading, notice, reasonActions, update, refresh, shownPage) { page = it }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (noList) missing.forEach { MissingRow(it) }
            if (columns) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Column(Modifier.weight(1.35f)) { main.forEach { shown(it) } }
                    Column(Modifier.weight(1f)) { side.forEach { shown(it) } }
                }
            } else {
                sections.forEach { shown(it) }
            }
            footer?.takeIf { it.isNotEmpty() }?.let {
                Text(it, Modifier.padding(16.dp, 12.dp, 16.dp, 6.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * The yellow sign. With an update from the model it has two pages, the update
 * first; a swipe that no row takes turns them, and so do the dots.
 */
@Composable
private fun AttentionSign(
    briefing: BriefingState,
    oldOverdue: Int,
    nextTasks: NextTasksState,
    loading: Boolean,
    notice: String?,
    actionsFor: (AttentionReason) -> RowActions,
    update: String?,
    refresh: (@Composable () -> Unit)?,
    shown: Int,
    onPage: (Int) -> Unit,
) {
    val ink = MaterialTheme.colorScheme.onPrimaryContainer
    val paged = update != null
    val turnTo by rememberUpdatedState(onPage)
    var travel by remember { mutableFloatStateOf(0f) }
    val turn = with(LocalDensity.current) { 48.dp.toPx() }
    val drag = rememberDraggableState { travel += it }
    Surface(color = signColor(), contentColor = ink) {
        Column(
            Modifier.fillMaxWidth()
                .draggable(
                    drag, Orientation.Horizontal, enabled = paged,
                    onDragStarted = { travel = 0f },
                    onDragStopped = {
                        if (travel <= -turn) turnTo(1)
                        if (travel >= turn) turnTo(0)
                    },
                )
                .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.US)), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text(LocalTime.now().format(DateTimeFormatter.ofPattern("H:mm")), fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
            if (shown == 0) {
                Column(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    update?.let { Text(markdownText(it), fontSize = 22.sp, lineHeight = 27.sp, fontWeight = FontWeight.Black) }
                }
            } else {
                Mechanical(briefing, oldOverdue, nextTasks, loading, notice, actionsFor)
            }
            if (paged || refresh != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (paged) {
                        listOf("Suggestion", "To do").forEachIndexed { index, name ->
                            Box(
                                Modifier.size(32.dp)
                                    .clickable(role = Role.Tab) { turnTo(index) }
                                    .semantics { contentDescription = name; selected = shown == index },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(Modifier.size(10.dp).border(2.dp, ink, CircleShape)
                                    .background(if (shown == index) ink else Color.Transparent, CircleShape))
                            }
                        }
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        // The button's usual colour is lost on the yellow.
                        refresh?.let {
                            MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(primary = ink)) { it() }
                        }
                    }
                }
            }
        }
    }
}

/** The first thing to act on, big, and how many more; only the date when there is nothing. */
@Composable
private fun Mechanical(
    briefing: BriefingState,
    oldOverdue: Int,
    nextTasks: NextTasksState,
    loading: Boolean,
    notice: String?,
    actionsFor: (AttentionReason) -> RowActions,
) {
    val ink = MaterialTheme.colorScheme.onPrimaryContainer
    @Composable
    fun big(text: String, modifier: Modifier = Modifier) = Text(
        text, modifier.semantics { heading() }, fontSize = 34.sp, lineHeight = 36.sp, fontWeight = FontWeight.Black,
        maxLines = 3, overflow = TextOverflow.Ellipsis,
    )
    @Composable
    fun small(text: String) = Text(text, Modifier.padding(vertical = 8.dp), fontWeight = FontWeight.Bold)
    val first = briefing.reasons.firstOrNull()
    Column(Modifier.padding(top = 12.dp)) {
        when {
            first != null -> {
                // Keyed: a swipe belongs to its item, not to whatever takes its place.
                key(first.domain, first.taskId ?: first.title) {
                    val actions = actionsFor(first)
                    val title = first.title ?: first.domain.replaceFirstChar { it.uppercase() }
                    SwipeRow(onDone = actions.onDone, onSkip = actions.onSkip) {
                        Row(
                            Modifier.fillMaxWidth().background(signColor()).opens(title, actions.onOpen),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                                big(title)
                                first.recommendedAction?.let { Text(it, fontWeight = FontWeight.Bold) }
                            }
                            actions.onDone?.let { RoundCheck(actions.done, ink, "Done: $title", it) }
                        }
                    }
                }
                val more = briefing.reasons.size - 1 + oldOverdue
                if (more > 0) {
                    var all by remember { mutableStateOf(false) }
                    Text(if (all) "Show less" else "+$more more",
                        Modifier.clickable(role = Role.Button) { all = !all }.heightIn(min = 48.dp).wrapContentHeight(),
                        fontWeight = FontWeight.Bold, textDecoration = TextDecoration.Underline)
                    if (all) {
                        briefing.reasons.drop(1).forEach { reason ->
                            key(reason.domain, reason.taskId ?: reason.title) {
                                val actions = actionsFor(reason)
                                val title = reason.title ?: reason.domain.replaceFirstChar { it.uppercase() }
                                Row(Modifier.fillMaxWidth().opens(title, actions.onOpen).heightIn(min = 48.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(title, fontWeight = FontWeight.Bold)
                                        reason.recommendedAction?.let { Text(it, fontSize = 12.sp) }
                                    }
                                    actions.onDone?.let { RoundCheck(actions.done, ink, "Done: $title", it) }
                                }
                            }
                        }
                        // Only counted on the sign; the tasks themselves are in the list below.
                        if (oldOverdue > 0) small("$oldOverdue long overdue")
                    }
                }
            }
            oldOverdue > 0 -> big("$oldOverdue overdue")
            // Unknown is not the same as clear.
            loading -> small("Loading")
            notice != null -> {
                big("Not synced yet")
                if (notice.isNotEmpty()) small(notice)
            }
            else -> nextUp(nextTasks)?.let { small(it) }
        }
    }
}

private fun Modifier.opens(title: String, onOpen: (() -> Unit)?): Modifier =
    if (onOpen == null) this else clickable(onClickLabel = "Open $title", onClick = onOpen)

/**
 * The one control that marks something done: a circle, filled once done. Anything
 * that can be finished uses this, never a square box; a box is for picking things.
 * [label] is "Done: <what>".
 */
@Composable
fun RoundCheck(checked: Boolean, ink: Color, label: String, onClick: () -> Unit) =
    RoundCheck(checked, ink, label, enabled = true, onClick = onClick)

/**
 * [RoundCheck] that can be switched off: faint while open, unchanged once done.
 * [compact] is the small mark of a calendar block; there [target] is widened by
 * drawing it over the block, which is too short to hold a full one.
 */
@Composable
fun RoundCheck(
    checked: Boolean, ink: Color, label: String, enabled: Boolean, compact: Boolean = false,
    target: Dp = if (compact) 24.dp else 48.dp, onClick: () -> Unit,
) {
    Box(
        Modifier.size(target)
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = { onClick() })
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(if (compact) 14.dp else 26.dp)
                .alpha(if (enabled || checked) 1f else 0.38f)
                .background(if (checked) Signboard.Yellow else Color.Transparent, CircleShape)
                .border(if (compact) 1.5.dp else 2.5.dp, if (checked) Signboard.Charcoal else ink, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Text("✓", color = Signboard.Charcoal, fontWeight = FontWeight.Black,
                    fontSize = if (compact) 9.sp else TextUnit.Unspecified, lineHeight = if (compact) 10.sp else TextUnit.Unspecified)
            }
        }
    }
}

private fun nextUp(state: NextTasksState): String? {
    val next = state.events.firstOrNull { it.start != null }?.let { it.title to it.start }
        ?: state.tasks.firstOrNull()?.let { it.title to it.start }
        ?: return null
    return "Next up: ${next.first}" + (next.second?.let { " at ${boardTime(it)}" } ?: "") + "."
}

/** "10:00" today, "Sat" another day, blank with no time. */
private fun boardTime(start: String?): String {
    if (start == null) return ""
    val at = runCatching { LocalDateTime.parse(start.take(19)) }.getOrNull() ?: return ""
    return at.format(DateTimeFormatter.ofPattern(if (at.toLocalDate() == LocalDate.now()) "H:mm" else "EEE", Locale.US))
}

@Composable
private fun darkTheme() = MaterialTheme.colorScheme.background.luminance() < 0.5f

/** Red that reads on the board, which is dark in both themes. */
private val BOARD_SHORT = Color(0xFFFF8A7A)

/** The departure board: today's events and tasks, soonest first, and the other tasks folded under "Later". */
@Composable
private fun Board(
    title: String,
    state: NextTasksState,
    later: Set<String>,
    notes: Map<String, TaskNote>,
    completingTaskId: String?,
    onComplete: ((String) -> Unit)?,
    onOpen: ((String) -> Unit)?,
    caughtUp: Boolean,
    onAdd: (() -> Unit)?,
    onOpenEvent: ((String) -> Unit)?,
) {
    // Work there is not time for is never folded away.
    val (after, today) = state.tasks.partition { it.id in later && notes[it.id]?.flag == null }
    val rows = state.events.map { Triple(it.start, it.title, null as String?) } +
        today.map { Triple(it.start, it.title, it.id as String?) }
    // With nothing to list and no leave to say so, the heading alone would say nothing.
    if (rows.isNotEmpty() || caughtUp || onAdd != null) {
        SectionLabel(title)
        Departures(rows, notes, completingTaskId, onComplete, onOpen, onAdd, onOpenEvent)
    }
    if (after.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = !open }, Modifier.padding(horizontal = 10.dp)) { Text("Later (${after.size})") }
    if (open) Departures(after.map { Triple(it.start, it.title, it.id as String?) }, notes, completingTaskId, onComplete, onOpen)
}

@Composable
private fun Departures(
    rows: List<Triple<String?, String, String?>>,
    notes: Map<String, TaskNote>,
    completingTaskId: String?,
    onComplete: ((String) -> Unit)?,
    onOpen: ((String) -> Unit)?,
    onAdd: (() -> Unit)? = null,
    onOpenEvent: ((String) -> Unit)? = null,
) {
    // With no times to show, the titles start at the edge.
    val timed = rows.any { it.first != null || it.third == null }
    val board = if (darkTheme()) MaterialTheme.colorScheme.surfaceContainer else Signboard.Charcoal
    Surface(Modifier.padding(horizontal = 10.dp), color = board, contentColor = Signboard.BoardInk, shape = RoundedCornerShape(6.dp)) {
        Column(Modifier.fillMaxWidth()) {
            rows.sortedBy { it.first ?: "~" }.forEachIndexed { index, (start, title, taskId) ->
                key(taskId ?: "$start $title") {
                    if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 1.dp, color = Signboard.BoardLine)
                    val busy = taskId != null && taskId == completingTaskId
                    val complete = if (taskId != null && onComplete != null && !busy) ({ onComplete(taskId) }) else null
                    val open = when {
                        taskId != null -> onOpen?.let { { it(taskId) } }
                        // An all-day event on this board is today's.
                        else -> onOpenEvent?.let { { it(start ?: LocalDate.now().toString()) } }
                    }
                    SwipeRow(onDone = complete) {
                        Row(
                            Modifier.fillMaxWidth().background(board).opens(title, open)
                                .heightIn(min = 52.dp).padding(start = 12.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (timed) Text(if (taskId == null && start == null) "All day" else boardTime(start), Modifier.width(52.dp), color = Signboard.Yellow, fontWeight = FontWeight.ExtraBold)
                            Column(Modifier.weight(1f)) {
                                Text(title, fontWeight = FontWeight.Bold, textDecoration = if (busy) TextDecoration.LineThrough else null)
                                if (taskId == null) Text("Event", color = Signboard.BoardMuted, fontSize = 12.sp)
                                else notes[taskId]?.let {
                                    Text(it.text, color = if (it.short) BOARD_SHORT else Signboard.BoardMuted, fontSize = 12.sp,
                                        fontWeight = if (it.short) FontWeight.Bold else null)
                                    it.flag?.let { flag ->
                                        Text(flag, Modifier.padding(top = 2.dp)
                                            .background(BOARD_SHORT, RoundedCornerShape(3.dp))
                                            .padding(horizontal = 6.dp, vertical = 1.dp),
                                            color = Signboard.Charcoal, fontSize = 13.sp, fontWeight = FontWeight.Black)
                                    }
                                }
                            }
                            if (taskId != null && onComplete != null) {
                                RoundCheck(busy, Signboard.BoardInk, "Done: $title") { complete?.invoke() }
                            }
                        }
                    }
                }
            }
            if (onAdd != null) {
                if (rows.isNotEmpty()) HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 1.dp, color = Signboard.BoardLine)
                Row(
                    Modifier.fillMaxWidth().addClickable(onAdd)
                        .heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(32.dp).background(Signboard.Yellow, CircleShape), contentAlignment = Alignment.Center) {
                        Text("+", color = Signboard.Charcoal, fontWeight = FontWeight.Black, fontSize = 20.sp)
                    }
                    Text("Add a task", Modifier.padding(start = 12.dp), fontSize = 18.sp, fontWeight = FontWeight.Black)
                }
            } else if (rows.isEmpty()) {
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(32.dp).background(Signboard.Yellow, CircleShape), contentAlignment = Alignment.Center) {
                        Text("✓", color = Signboard.Charcoal, fontWeight = FontWeight.Black, fontSize = 18.sp)
                    }
                    Text("All caught up!", Modifier.padding(start = 12.dp), fontSize = 18.sp, fontWeight = FontWeight.Black)
                }
            }
        }
    }
}

@Composable
private fun MissingRow(source: MissingSource) {
    Surface(
        Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 8.dp),
        color = Signboard.Blue,
        contentColor = Color.White,
        shape = RoundedCornerShape(6.dp),
    ) {
        Row(
            Modifier.then(source.onFix?.let { Modifier.clickable(role = Role.Button, onClick = it) } ?: Modifier)
                .heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(source.label, Modifier.weight(1f), fontWeight = FontWeight.ExtraBold)
            if (source.onFix != null) Text("›", fontWeight = FontWeight.Black, fontSize = 20.sp)
        }
    }
}

/** One block per session in the target, so what is left can be counted. */
@Composable
private fun Segments(done: Int, of: Int) {
    val segments = gymSegments(done, of) ?: return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        segments.forEach { filled ->
            Box(Modifier.weight(1f).height(10.dp)
                .background(Color.White.copy(alpha = if (filled) 1f else 0.3f), RoundedCornerShape(3.dp)))
        }
    }
}

/** The blue panels for money and gym, in the order picked. */
@Composable
private fun Gates(tiles: List<TodayTile>, briefing: BriefingState, gymActions: RowActions) {
    val money = briefing.discretionaryDollars ?: briefing.discretionaryCurrentDollars
    val gym = briefing.gymLast7d
    val target = briefing.gymTarget
    val shown = tiles.filter {
        when (it.kind) {
            TileKind.MONEY -> money != null
            TileKind.GYM -> gym != null && target != null
        }
    }
    if (shown.isEmpty()) return
    Row(
        Modifier.padding(start = 10.dp, end = 10.dp, top = 12.dp).height(IntrinsicSize.Max),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val half = Modifier.weight(1f).fillMaxHeight()
        shown.forEach { tile ->
            when (tile.kind) {
                TileKind.MONEY -> if (money != null) {
                    val age = briefing.moneyAsOfEpochMillis?.let { staleMoneyAge(it, System.currentTimeMillis()) }
                    var categories by remember { mutableStateOf(false) }
                    Gate(tile.title, formatMoney(money), age, half,
                        RowActions(onOpen = { categories = true }.takeIf { briefing.ynabCategoryBalances.isNotEmpty() }))
                    if (categories) MoneyCategoriesDialog(briefing, money) { categories = false }
                }
                TileKind.GYM -> if (gym != null && target != null) {
                    Gate(tile.title, "$gym/$target", null, half, gymActions, gym to target)
                }
            }
        }
    }
}

@Composable
private fun Gate(label: String, value: String, note: String?, modifier: Modifier, actions: RowActions = RowActions(),
    segments: Pair<Int, Int>? = null) {
    Surface(modifier, color = Signboard.Blue,
        contentColor = Color.White, shape = RoundedCornerShape(6.dp)) {
        Row(Modifier.opens(label, actions.onOpen)) {
            Column(Modifier.weight(1f).padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(label, fontSize = 14.sp)
                Text(value, fontSize = 32.sp, lineHeight = 34.sp, fontWeight = FontWeight.Black)
                segments?.let { (done, of) -> Segments(done, of) }
                note?.let { Text(it, fontSize = 12.sp, lineHeight = 16.sp) }
            }
            actions.onDone?.let {
                RoundCheck(actions.done, Color.White, "Done: gym today", it)
            }
        }
    }
}

/** Routines as ruled lines, one each. */
@Composable
private fun Routines(title: String, routines: List<RoutineLane>) {
    if (routines.isEmpty()) return
    SectionLabel(title)
    routines.forEach { lane ->
        key(lane.id) {
            SwipeRow(onDone = lane.actions.onDone, onSkip = lane.actions.onSkip) {
                Lane(lane.title, lane.state, lane.actions, lane.lastDone, lane.onMove)
            }
        }
    }
}

@Composable
private fun ComingUp(title: String, events: List<NotableEvent>, onOpenEvent: ((String) -> Unit)?) {
    if (events.isEmpty()) return
    SectionLabel(title)
    events.forEach { event ->
        Lane(event.title, listOfNotNull(comingDay(event), notableEventTime(event)).joinToString(" "),
            RowActions(onOpen = onOpenEvent?.let { { it(event.start ?: event.date) } }))
    }
}

/** A block with no rows of its own on Today, drawn as the text a widget would show. */
@Composable
private fun BlockCard(card: Card) {
    if (card.title.isNotEmpty()) SectionLabel(card.title)
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        card.headline?.let { Text(it, fontSize = 32.sp, lineHeight = 34.sp, fontWeight = FontWeight.Black) }
        card.lines.forEach { Text(it) }
    }
}

/** "Sat 9 Jan": two weeks ahead, a weekday alone could be either. */
private fun comingDay(event: NotableEvent): String =
    runCatching { LocalDate.parse(event.date).format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.US)) }
        .getOrDefault(notableEventDay(event))

@Composable
private fun Lane(
    title: String,
    state: String,
    actions: RowActions = RowActions(),
    lastDone: LocalDate? = null,
    onMove: ((LocalDate, LocalDate) -> Unit)? = null,
) {
    val today = LocalDate.now()
    val done = lastDone?.takeIf { onMove != null && it > today.minusDays(7) }
    val words = done?.let { doneText(it, today) }
    // "Done today, 2 of 4" is itself the thing to tap.
    val inState = words != null && state.startsWith(words)
    var moving by remember { mutableStateOf<LocalDate?>(null) }
    moving?.let { from -> MoveDayDialog(from, today, { onMove?.invoke(from, it) }) { moving = null } }
    val move = Modifier.clickable(onClickLabel = "Move to another day") { moving = done }
        .padding(horizontal = 8.dp, vertical = 9.dp)
    Column(Modifier.background(MaterialTheme.colorScheme.background)) {
        Row(
            Modifier.fillMaxWidth().opens(title, actions.onOpen).heightIn(min = 48.dp)
                .padding(start = 16.dp, end = if (actions.onDone != null) 2.dp else 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, Modifier.weight(1f).padding(vertical = 9.dp), fontWeight = FontWeight.Bold)
            if (words != null && !inState) {
                Text(words, move, fontWeight = FontWeight.SemiBold, textDecoration = TextDecoration.Underline)
            }
            // "Skipped" is itself the way back.
            val stateTap = when {
                actions.onUnskip != null -> Modifier.clickable(onClickLabel = "Unskip", onClick = actions.onUnskip)
                    .padding(horizontal = 8.dp, vertical = 14.dp)
                inState -> move
                else -> Modifier.padding(start = 8.dp)
            }
            Text(state, stateTap, fontWeight = FontWeight.SemiBold,
                textDecoration = TextDecoration.Underline.takeIf { inState || actions.onUnskip != null })
            actions.onDone?.let { RoundCheck(actions.done, MaterialTheme.colorScheme.onBackground, "Done: $title", it) }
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
