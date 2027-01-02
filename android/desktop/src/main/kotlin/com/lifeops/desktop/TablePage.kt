package com.lifeops.desktop

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.FilterChip
import com.lifeops.briefing.ui.RoundCheck
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.allTagNames
import com.lifeops.briefing.views.SavedView
import com.lifeops.briefing.views.SortBy
import java.time.Instant
import java.time.ZoneId

/** False until issue #28 draws the page; while false nothing lists it or leads there. */
internal const val TABLE_PAGE_READY = true

/** The test tag of the table itself, which takes the keys. */
internal const val TABLE_TAG = "table"

/** The test tag of the title filter. */
internal const val TABLE_FILTER_TAG = "table-filter"

private const val INDENT = 16

/** The size of the fold triangle's click target, and the least height of a cell, in dp. */
private const val TARGET = 24

/** The columns that stay put, and those that scroll sideways past them. */
private val PINNED = listOf(TableColumn.DONE, TableColumn.TITLE)
private val SCROLLED = TableColumn.values().filterNot { it in PINNED }

/** A cell being typed in, and the tasks the typing is for. */
private data class Editing(val row: String, val column: TableColumn, val ids: List<String>)

/** Every task in a table. [onOpenTask] shows one on the Tasks page. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TablePage(
    tasks: List<SyncTask>, commands: TaskCommands?, hours: WorkHours, now: Instant, busy: List<TimeSpan>,
    /** The views the user saved, offered beside the built-in ones. */
    saved: List<SavedView> = emptyList(),
    onOpenTask: (String) -> Unit,
) {
    val builtIn = TableShow.values().map { it.view }
    val choices = builtIn + saved.filter { view -> builtIn.none { it.id == view.id } }
    var chosen by remember { mutableStateOf(TableShow.ALL.view.id) }
    // A view deleted on another device falls back to every task.
    val show = choices.find { it.id == chosen } ?: TableShow.ALL.view
    var sort by remember { mutableStateOf(SortBy.HAND) }
    var showDone by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var collapsed by remember { mutableStateOf(emptySet<String>()) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var anchor by remember { mutableStateOf<String?>(null) }
    var place by remember { mutableStateOf(TableCursor()) }
    var editing by remember { mutableStateOf<Editing?>(null) }
    var typed by remember { mutableStateOf(TextFieldValue("")) }
    var line by remember { mutableStateOf("") }
    /** The task that is to wait for a new one. */
    var under by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    val steps = remember { mutableStateListOf<TableStep>() }

    val zone = ZoneId.systemDefault()
    val known = allTagNames(tasks)
    val ctx = remember(tasks, hours, now, known) { TableContext(tasks, hours.sets, now, zone, known) }
    val shown = remember(ctx, show, text, sort, showDone) { tableShown(show, text, sort, showDone, tasks, ctx) }
    val rows = remember(shown, collapsed, sort) { tableRows(shown, collapsed, partOrder = sort == SortBy.HAND) }
    // Where the cursor's row was, so that a task that leaves the list does not take it to the top.
    val last = remember { intArrayOf(0) }
    val cursor = settled(place, rows, last[0])
    rows.indexOfFirst { it.key == cursor.row }.takeIf { it >= 0 }?.let { last[0] = it }
    val step = steps.lastOrNull { it.happened(tasks) }

    val table = remember { FocusRequester() }
    val filterField = remember { FocusRequester() }
    val lineField = remember { FocusRequester() }
    val list = rememberLazyListState()
    val across = rememberScrollState()
    val density = LocalDensity.current
    LaunchedEffect(Unit) { table.requestFocus() }
    // The cell with the cursor stays on screen.
    LaunchedEffect(cursor.row, rows.size) {
        val at = rows.indexOfFirst { it.key == cursor.row }
        val visible = list.layoutInfo.visibleItemsInfo
        if (at >= 0 && visible.size > 2 && (at <= visible.first().index || at >= visible.last().index)) {
            list.scrollToItem(maxOf(0, at - visible.size / 2))
        }
    }
    fun put(next: TableCursor) {
        place = next
    }

    fun keep(done: TableStep) {
        steps += done
        if (steps.size > 20) steps.removeAt(0)
    }

    fun save(edit: TableEdit): Boolean = when (edit) {
        is TableEdit.Refused -> {
            note = edit.why
            false
        }
        is TableEdit.Change -> {
            note = null
            if (edit.changes.isNotEmpty() && commands != null) {
                val done = TableStep("Changed ${counted(edit.changes.size)}", edit.changes)
                keep(done)
                commands.changeAll(done.edits)
            }
            true
        }
    }

    fun finish(ids: List<String>) {
        val done = toggleDone(ids, tasks) ?: return
        if (commands == null) return
        keep(done)
        note = null
        // Through completeAll, which asks about open parts.
        if (done.finished.isNotEmpty()) commands.completeAll(done.finished)
        done.reopened.forEach { commands.setCompleted(it, false) }
    }

    fun undo() {
        val back = step ?: return
        if (commands == null) return
        steps.remove(back)
        back.undo(tasks, commands)
    }

    fun edit(at: TableCursor) {
        val task = ctx.byId[at.task] ?: return
        val column = at.column
        if (commands == null || column == TableColumn.SOURCE) return
        val ids = if (column.bulk) targets(at, selected, rows) else listOf(at.task)
        when (column) {
            TableColumn.DONE -> finish(ids)
            TableColumn.IN_ORDER -> save(tableEdit(ids, column, if (task.partsInOrder) "no" else "yes", ctx))
            else -> {
                val value = cellText(task, column, ctx)
                typed = TextFieldValue(value, TextRange(0, value.length))
                editing = Editing(at.row, column, ids)
                note = null
            }
        }
    }

    /** False when what was typed is refused, and the cell stays open. */
    fun commit(): Boolean {
        val open = editing ?: return true
        if (!save(tableEdit(open.ids, open.column, typed.text, ctx))) return false
        editing = null
        table.requestFocus()
        return true
    }

    fun add() {
        val made = newTask(line, under, ctx)
        if (made == null || commands == null) return
        made.addTo(commands)
        line = ""
    }

    fun act(action: TableAction) {
        when (action) {
            TableAction.UP, TableAction.DOWN, TableAction.LEFT, TableAction.RIGHT,
            TableAction.ROW_START, TableAction.ROW_END -> {
                anchor = null
                put(moved(cursor, action, rows))
            }
            TableAction.EXTEND_UP, TableAction.EXTEND_DOWN -> {
                val from = anchor ?: cursor.row
                anchor = from
                val next = moved(cursor, action, rows)
                put(next)
                selected = rowsBetween(rows, from, next.row)
            }
            TableAction.EDIT -> edit(cursor)
            TableAction.SELECT -> if (cursor.task.isNotEmpty()) {
                selected = if (cursor.task in selected) selected - cursor.task else selected + cursor.task
            }
            TableAction.SELECT_ALL -> selected = rows.mapTo(LinkedHashSet()) { it.task.id }
            TableAction.CLEAR -> {
                selected = emptySet()
                anchor = null
                note = null
            }
            TableAction.UNDO -> undo()
            TableAction.FINISH -> finish(targets(cursor, selected, rows))
            TableAction.LATER -> save(shiftDue(targets(cursor, selected, rows), 1, ctx))
            TableAction.EARLIER -> save(shiftDue(targets(cursor, selected, rows), -1, ctx))
            TableAction.COLLAPSE -> collapsed = collapsed + cursor.row
            TableAction.EXPAND -> collapsed = collapsed - cursor.row
            // The line is only there when something can be added.
            TableAction.NEW -> if (commands != null) {
                under = null
                lineField.requestFocus()
            }
            TableAction.NEW_PART -> if (commands != null) {
                under = cursor.task.takeIf { it.isNotEmpty() }
                lineField.requestFocus()
            }
            TableAction.FILTER -> filterField.requestFocus()
            TableAction.OPEN -> if (cursor.task.isNotEmpty()) onOpenTask(cursor.task)
        }
    }

    Column(Modifier.fillMaxSize()) {
        // Wraps, so that the filter keeps a width it can be read at.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val middle = Modifier.align(Alignment.CenterVertically)
            choices.forEach { choice ->
                FilterChip(selected = show.id == choice.id, label = { Text(choice.name) },
                    onClick = { chosen = choice.id }, modifier = middle)
            }
            FilterChip(selected = showDone, label = { Text("Done too") }, onClick = { showDone = !showDone },
                modifier = middle)
            TextButton(onClick = {
                sort = SortBy.values()[(sort.ordinal + 1) % SortBy.values().size]
            }, modifier = middle) { Text("Sort: ${sort.name.lowercase()}") }
            // As wide as its words, and no taller than the chips beside it need.
            FilterField(text, { text = it }, middle.width((220 * maxOf(1f, density.fontScale)).dp)
                .testTag(TABLE_FILTER_TAG).focusRequester(filterField).onPreviewKeyEvent {
                    val leave = it.type == KeyEventType.KeyDown &&
                        (it.key == Key.Enter || it.key == Key.Escape || it.key == Key.Tab)
                    if (leave) table.requestFocus()
                    leave
                })
        }
        if (commands != null) {
            OutlinedTextField(line, { line = it }, Modifier.fillMaxWidth().focusRequester(lineField).onPreviewKeyEvent {
                if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (it.key) {
                    Key.Enter, Key.NumPadEnter -> add()
                    Key.Escape, Key.Tab -> {
                        under = null
                        table.requestFocus()
                    }
                    else -> return@onPreviewKeyEvent false
                }
                true
            }, label = {
                val whole = under?.let { ctx.byId[it]?.title }
                Text(
                    if (whole == null) "New task (Ctrl+Enter; Ctrl+Shift+Enter for one the row waits for)"
                    else "New task that $whole waits for",
                )
            }, singleLine = true)
        }
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        if (step != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(step.label, Modifier.weight(1f))
                TextButton(onClick = { undo(); table.requestFocus() }) { Text("Undo (Ctrl+Z)") }
            }
        }
        val chosen = rows.map { it.task.id }.filter { it in selected }.distinct().size
        // Always there, so that picking a second row does not push the rows down.
        Text(if (chosen > 1) "$chosen selected · edits apply to all" else "", style = MaterialTheme.typography.bodySmall)
        BoxWithConstraints(
            Modifier.weight(1f).fillMaxWidth().focusRequester(table).testTag(TABLE_TAG).onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val open = editing
                if (open != null) {
                    when (editAction(event.key, event.isShiftPressed, open.column == TableColumn.DETAIL)) {
                        null -> return@onPreviewKeyEvent false
                        EditAction.CANCEL -> {
                            editing = null
                            note = null
                            table.requestFocus()
                        }
                        EditAction.COMMIT_DOWN -> if (commit()) put(moved(cursor, TableAction.DOWN, rows))
                        EditAction.COMMIT_RIGHT -> if (commit()) put(moved(cursor, TableAction.RIGHT, rows))
                        EditAction.COMMIT_LEFT -> if (commit()) put(moved(cursor, TableAction.LEFT, rows))
                    }
                    true
                } else {
                    val action = tableAction(event.key, event.isCtrlPressed || event.isMetaPressed,
                        event.isShiftPressed, event.isAltPressed)
                    if (action != null) act(action)
                    action != null
                }
            }.focusable(),
        ) {
            val widths = TableColumn.values().associateWith { columnWidth(it, density.fontScale, maxWidth.value) }
            // What is left beside the pinned columns; known before anything is scrolled.
            val viewport = with(density) { (maxWidth - PINNED.sumOf { widths.getValue(it) }.dp).roundToPx() }
            // The cell with the cursor stays on screen.
            LaunchedEffect(cursor.column, viewport, widths) {
                if (cursor.column in PINNED || viewport <= 0) return@LaunchedEffect
                val before = SCROLLED.takeWhile { it != cursor.column }.sumOf { widths.getValue(it) }
                val from = with(density) { before.dp.roundToPx() }
                val to = with(density) { (before + widths.getValue(cursor.column)).dp.roundToPx() }
                // A cell wider than the room shows its start.
                if (from < across.value || to - from > viewport) across.scrollTo(from)
                else if (to > across.value + viewport) across.scrollTo(to - viewport)
            }
            Column(Modifier.fillMaxSize()) {
                TableLine(across, Modifier) { column ->
                    Text(column.label, Modifier.width(widths.getValue(column).dp).padding(horizontal = 4.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
                HorizontalDivider()
                LazyColumn(Modifier.fillMaxSize(), state = list) {
                    itemsIndexed(rows, key = { _, row -> row.key }) { _, row ->
                        val picked = row.task.id in selected
                        val back = if (picked) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surface
                        TableLine(across, Modifier.background(back)) { column ->
                            val here = row.key == cursor.row && column == cursor.column
                            val open = editing?.let { it.row == row.key && it.column == column } == true
                            val cell = Modifier.width(widths.getValue(column).dp).then(
                                if (here) Modifier.border(2.dp, MaterialTheme.colorScheme.primary) else Modifier,
                            )
                            if (open) {
                                CellField(typed, column == TableColumn.DETAIL, cell) { typed = it }
                            } else {
                                // A click moves the cursor there; a click on the cursor edits.
                                val click = {
                                    editing = null
                                    anchor = null
                                    val next = TableCursor(row.key, row.task.id, column)
                                    put(next)
                                    table.requestFocus()
                                    if (here || column == TableColumn.DONE) edit(next)
                                }
                                // Finished with the round control, as everywhere.
                                val done = column == TableColumn.DONE
                                val press = if (done) cell else cell.clickable(onClick = click)
                                // The title makes less room above and below: its fold target is taller than text.
                                val pad = if (column == TableColumn.TITLE) 2.dp else 6.dp
                                Box(press.heightIn(min = TARGET.dp).padding(horizontal = 4.dp, vertical = pad)) {
                                    if (done) RoundCheck(
                                        row.task.completed, MaterialTheme.colorScheme.onSurfaceVariant,
                                        "Done: ${row.task.title}", enabled = true, compact = true, onClick = click,
                                    ) else CellText(row, column, ctx) {
                                        collapsed = if (row.expanded) collapsed + row.key else collapsed - row.key
                                    }
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilterField(value: String, onChange: (String) -> Unit, modifier: Modifier) {
    val touched = remember { MutableInteractionSource() }
    val style = MaterialTheme.typography.bodySmall
    BasicTextField(
        value, onChange, modifier.heightIn(min = 36.dp), singleLine = true, interactionSource = touched,
        textStyle = style.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
    ) { field ->
        OutlinedTextFieldDefaults.DecorationBox(
            value, field, enabled = true, singleLine = true, visualTransformation = VisualTransformation.None,
            interactionSource = touched, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            placeholder = { Text("Filter by title (Ctrl+F)", style = style, maxLines = 1) },
        )
    }
}

/** One line of the table: the pinned cells, then the rest, which scroll [across] together. */
@Composable
private fun TableLine(across: ScrollState, modifier: Modifier, cell: @Composable (TableColumn) -> Unit) {
    Row(modifier.fillMaxWidth()) {
        PINNED.forEach { cell(it) }
        Row(Modifier.weight(1f).horizontalScroll(across)) { SCROLLED.forEach { cell(it) } }
    }
}

@Composable
private fun CellText(row: TableRow, column: TableColumn, ctx: TableContext, onFold: () -> Unit) {
    val task = row.task
    val style = MaterialTheme.typography.bodySmall
    when (column) {
        // The cell is the checkbox and says what it is; the glyph only draws it.
        TableColumn.DONE -> Unit
        TableColumn.TITLE -> Row(
            Modifier.padding(start = (row.depth * INDENT).dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            val fold = if (!row.hasParts) Modifier else Modifier
                .clickable(role = Role.Button, onClick = onFold)
                .semantics {
                    contentDescription = (if (row.expanded) "Hide" else "Show") + " what ${task.title} waits for"
                    stateDescription = if (row.expanded) "Expanded" else "Collapsed"
                }
            Box(Modifier.size(TARGET.dp).then(fold), contentAlignment = Alignment.Center) {
                if (row.hasParts) {
                    Text(if (row.expanded) "\u25BE" else "\u25B8", Modifier.clearAndSetSemantics {}, style = style)
                }
            }
            Text(task.title, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis,
                textDecoration = TextDecoration.LineThrough.takeIf { task.completed })
        }
        // A date in another year is too long for one line: it wraps, never cut.
        else -> Text(cellText(task, column, ctx).replace('\n', ' '), style = style,
            maxLines = if (column == TableColumn.START || column == TableColumn.DUE) 2 else 1,
            overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun CellField(value: TextFieldValue, lines: Boolean, modifier: Modifier, onChange: (TextFieldValue) -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    BasicTextField(
        value, onChange, modifier.focusRequester(focus).testTag("cell").padding(horizontal = 4.dp, vertical = 6.dp),
        singleLine = !lines,
        textStyle = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
    )
}
