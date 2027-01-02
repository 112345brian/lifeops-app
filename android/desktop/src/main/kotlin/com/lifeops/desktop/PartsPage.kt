package com.lifeops.desktop

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.availability.NotAvailableException
import com.lifeops.briefing.availability.requireCanFinish
import com.lifeops.briefing.durationWords
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.Blocker
import com.lifeops.briefing.tasks.DefaultPartRules
import com.lifeops.briefing.ui.RoundCheck
import com.lifeops.briefing.ui.ScreenTitle
import com.lifeops.briefing.ui.blockerWords
import com.lifeops.briefing.views.BuiltInViews
import com.lifeops.briefing.views.DefaultTaskViews
import com.lifeops.briefing.views.Status
import com.mohamedrejeb.compose.dnd.DragAndDropContainer
import com.mohamedrejeb.compose.dnd.drag.draggableItem
import com.mohamedrejeb.compose.dnd.drop.dropTarget
import com.mohamedrejeb.compose.dnd.rememberDragAndDropState
import java.time.Instant
import java.time.ZoneId

/** False until issue #27 draws the page; while false nothing lists it or leads there. */
internal const val PARTS_PAGE_READY = true

/** What letting go of a part's card over a column does. */
internal sealed interface BoardDrop {
    data class Complete(val id: String) : BoardDrop
    data class Refused(val why: String) : BoardDrop
    data object Ignored : BoardDrop
}

/** Only Done takes a card, and it completes it. The other columns say where a task stands, which
 * is worked out and cannot be set. [tasks] are those at the moment of letting go: one finished or
 * deleted since the drag began is left alone. */
internal fun boardDrop(id: String, onto: Status, tasks: List<SyncTask>, now: Long): BoardDrop {
    if (onto != Status.DONE) return BoardDrop.Ignored
    val task = tasks.find { it.id == id }?.takeUnless { it.completed } ?: return BoardDrop.Ignored
    return try {
        requireCanFinish(task, now, tasks)
        BoardDrop.Complete(id)
    } catch (refused: NotAvailableException) {
        BoardDrop.Refused(refused.message.orEmpty())
    }
}

/** The direct parts of [whole] under each status, every status present, in the whole's order. */
internal fun boardColumns(whole: String, tasks: List<SyncTask>, now: Instant): Map<Status, List<SyncTask>> {
    val by = DefaultPartRules.parts(whole, tasks).groupBy { DefaultTaskViews.status(it, tasks, now) }
    return Status.entries.associateWith { by[it].orEmpty() }
}

/** For each task, how many open tasks wait for it, as a dependency or as an earlier part. A whole
 * waiting for its own parts is not counted. */
internal fun blockingCounts(tasks: List<SyncTask>): Map<String, Int> {
    val ordered = tasks.any { it.partsInOrder }
    return tasks.filter { !it.completed && (ordered || it.dependenciesJson != "[]") }
        .flatMap { task ->
            DefaultPartRules.blockers(task.id, tasks).mapNotNull {
                when (it) {
                    is Blocker.WaitsFor -> it.id
                    is Blocker.EarlierPart -> it.id
                    else -> null
                }
            }.distinct()
        }
        .groupingBy { it }.eachCount()
}

/** The work left in [task] and all its parts, each counted once. */
internal fun timeLeft(task: SyncTask, tasks: List<SyncTask>): Long =
    (listOf(task) + DefaultPartRules.allParts(task.id, tasks))
        .filterNot { it.completed || it.noOwnWork }
        .sumOf { it.remainingDurationMillis }

/** Every task that has parts, the finished ones last. */
internal fun wholeTasks(tasks: List<SyncTask>, now: Instant, zone: ZoneId): List<SyncTask> =
    DefaultTaskViews.apply(BuiltInViews.PROJECTS, tasks, now, zone).flatMap { it.tasks }.sortedBy { it.completed }

/** Tasks with parts, laid out by what comes first. [onOpenTask] shows one on the Tasks page. */
@Composable
internal fun PartsPage(
    tasks: List<SyncTask>, commands: TaskCommands?, hours: WorkHours, now: Instant, busy: List<TimeSpan>,
    onOpenTask: (String) -> Unit,
) {
    // The wholes gone into, outermost first. One deleted or emptied elsewhere ends the trail.
    var path by remember { mutableStateOf(emptyList<String>()) }
    var board by remember { mutableStateOf(true) }
    var refused by remember { mutableStateOf<String?>(null) }
    val trail = remember(path, tasks) {
        path.takeWhile { DefaultPartRules.parts(it, tasks).isNotEmpty() }.mapNotNull { id -> tasks.find { it.id == id } }
    }
    val blocking = remember(tasks) { blockingCounts(tasks) }
    val whole = trail.lastOrNull()

    fun open(id: String) {
        refused = null
        if (DefaultPartRules.parts(id, tasks).isEmpty()) onOpenTask(id)
        else path = trail.map { it.id } + id
    }

    // Read when a card is let go, which may be after a reload.
    val latest by rememberUpdatedState(tasks)
    val at by rememberUpdatedState(now)
    val save by rememberUpdatedState(commands)
    fun drop(id: String, onto: Status) {
        when (val result = boardDrop(id, onto, latest, at.toEpochMilli())) {
            is BoardDrop.Complete -> { refused = null; save?.setCompleted(result.id, true) }
            is BoardDrop.Refused -> refused = result.why
            BoardDrop.Ignored -> Unit
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (whole == null) {
            ScreenTitle("Projects")
            val wholes = remember(tasks, now) { wholeTasks(tasks, now, ZoneId.systemDefault()) }
            if (wholes.isEmpty()) Text("No task waits for another yet.", Modifier.padding(16.dp))
            LazyColumn(Modifier.fillMaxSize()) {
                items(wholes, key = { it.id }) { task ->
                    // Every level, as Reports counts them.
                    val all = remember(task.id, tasks) { DefaultPartRules.allParts(task.id, tasks) }
                    // What it waits for is the count; only other reasons are said.
                    val why = remember(task.id, tasks) {
                        blockerWords(DefaultPartRules.blockers(task.id, tasks)
                            .filter { it is Blocker.EarlierPart || it is Blocker.WaitingOn }, tasks)
                    }
                    Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Open", role = Role.Button) { open(task.id) }
                        .testTag("whole-${task.id}").padding(16.dp, 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(task.title, fontWeight = FontWeight.Bold)
                            Text("${all.count { it.completed }} of ${all.size} done", style = MaterialTheme.typography.bodySmall)
                            why.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                        }
                        PartMarks(task, tasks, blocking)
                    }
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { refused = null; path = emptyList() }) { Text("All projects") }
                trail.dropLast(1).forEachIndexed { i, above ->
                    TextButton(onClick = { refused = null; path = trail.take(i + 1).map { it.id } }) { Text(above.title) }
                }
            }
            ScreenTitle(whole.title)
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                FilterChip(selected = board, onClick = { board = true }, label = { Text("Board") })
                FilterChip(selected = !board, onClick = { board = false }, label = { Text("List") })
                TextButton(onClick = { onOpenTask(whole.id) }) { Text("Open task") }
                PartMarks(whole, tasks, blocking)
            }
            refused?.let {
                Text(it, Modifier.padding(16.dp, 4.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
            }
            if (board) key(whole.id) {
                PartsBoard(remember(whole.id, tasks, now) { boardColumns(whole.id, tasks, now) }, tasks, blocking,
                    canDrag = commands != null, onOpen = ::open, onDrop = ::drop)
            } else {
                val parts = remember(whole.id, tasks) { DefaultPartRules.parts(whole.id, tasks) }
                LazyColumn(Modifier.fillMaxSize()) {
                    items(parts, key = { it.id }) { part ->
                        val why = remember(part.id, tasks) { blockerWords(DefaultPartRules.blockers(part.id, tasks), tasks) }
                        Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Open", role = Role.Button) { open(part.id) }
                            .testTag("part-${part.id}").padding(8.dp, 2.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.testTag("tick-${part.id}"), propagateMinConstraints = true) {
                                RoundCheck(part.completed, MaterialTheme.colorScheme.onSurfaceVariant,
                                    "Done: ${part.title}", enabled = commands != null) {
                                    if (!part.completed) drop(part.id, Status.DONE)
                                    else commands?.setCompleted(part.id, false)
                                }
                            }
                            Column(Modifier.weight(1f)) {
                                Text(part.title)
                                Text(DefaultTaskViews.status(part, tasks, now).label, style = MaterialTheme.typography.bodySmall)
                                why.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                            }
                            PartMarks(part, tasks, blocking)
                        }
                    }
                }
            }
        }
    }
}

/** "Blocking N" and the time left, whichever apply, each on a line of its own where both do not fit. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PartMarks(task: SyncTask, tasks: List<SyncTask>, blocking: Map<String, Int>) {
    val left = remember(task, tasks) { timeLeft(task, tasks) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        blocking[task.id]?.let {
            Text("Blocking $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary,
                maxLines = 1, softWrap = false)
        }
        if (left > 0) Text("${durationWords(left)} left", style = MaterialTheme.typography.bodySmall,
            maxLines = 1, softWrap = false)
    }
}

/**
 * The four columns. All four are drop targets to the library, though only Done does anything: it
 * gives a card to the target it overlaps most, so with Done alone a card that merely brushed it
 * would be completed.
 */
@Composable
private fun PartsBoard(
    columns: Map<Status, List<SyncTask>>, tasks: List<SyncTask>, blocking: Map<String, Int>, canDrag: Boolean,
    onOpen: (String) -> Unit, onDrop: (String, Status) -> Unit,
) {
    val dnd = rememberDragAndDropState<String>()
    DragAndDropContainer(state = dnd, modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(top = 12.dp)) {
            val columnWidth = (maxWidth - COLUMN_GAP * (columns.size - 1)) / columns.size
            // The card and what is dragged must be the same size: where it is over goes by the latter.
            val cardWidth = columnWidth - COLUMN_GAP * 2
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(COLUMN_GAP)) {
                columns.forEach { (status, parts) ->
                    val done = status == Status.DONE
                    val over = done && dnd.hoveredDropTargetKey == status.name
                    Column(
                        Modifier.width(columnWidth).fillMaxHeight()
                            .dropTarget(key = status.name, state = dnd, dropAnimationEnabled = done,
                                onDrop = { onDrop(it.data, status) })
                            .background(
                                if (over) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                RoundedCornerShape(10.dp),
                            )
                            .testTag("column-${status.name}")
                            .padding(COLUMN_GAP),
                    ) {
                        Text("${status.label} ${parts.size}", Modifier.padding(bottom = COLUMN_GAP).semantics { heading() },
                            fontWeight = FontWeight.Bold)
                        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(COLUMN_GAP)) {
                            parts.forEach { part ->
                                key(part.id) {
                                    val drag = if (!canDrag || part.completed) Modifier else Modifier.draggableItem(
                                        key = part.id, data = part.id, state = dnd,
                                        draggableContent = { PartCard(part, status, tasks, blocking, Modifier.width(cardWidth)) },
                                    )
                                    PartCard(part, status, tasks, blocking, Modifier.width(cardWidth).testTag("part-${part.id}")
                                        .alpha(if (dnd.isDragging(part.id)) 0.4f else 1f)
                                        .then(drag)
                                        .clickable(onClickLabel = "Open", role = Role.Button) { onOpen(part.id) })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PartCard(
    part: SyncTask, status: Status, tasks: List<SyncTask>, blocking: Map<String, Int>, modifier: Modifier,
) {
    val why = remember(part.id, tasks) { blockerWords(DefaultPartRules.blockers(part.id, tasks), tasks) }
    // The column says the status only to the eye.
    Surface(modifier.semantics(mergeDescendants = true) { stateDescription = status.label }, shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(10.dp)) {
            Text(part.title)
            why.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            PartMarks(part, tasks, blocking)
        }
    }
}

private val COLUMN_GAP: Dp = 8.dp
