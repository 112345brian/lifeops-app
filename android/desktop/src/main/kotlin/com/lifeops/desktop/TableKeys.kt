package com.lifeops.desktop

import androidx.compose.ui.input.key.Key

/* The Table page's keys, and where they move (issue #28). Letters that the window itself takes
 * (C, N, /) are left to it. */

internal enum class TableAction {
    UP, DOWN, LEFT, RIGHT, ROW_START, ROW_END, EXTEND_UP, EXTEND_DOWN,
    EDIT, SELECT, SELECT_ALL, CLEAR, UNDO, FINISH, LATER, EARLIER, COLLAPSE, EXPAND,
    NEW, NEW_PART, FILTER, OPEN,
}

/** What a key does while no cell is being typed in; null when it is not the table's. */
internal fun tableAction(key: Key, ctrl: Boolean, shift: Boolean, alt: Boolean): TableAction? = when {
    alt && !ctrl -> when (key) {
        Key.DirectionLeft -> TableAction.COLLAPSE
        Key.DirectionRight -> TableAction.EXPAND
        else -> null
    }
    alt -> null
    ctrl -> when (key) {
        Key.Z -> TableAction.UNDO.takeUnless { shift }
        Key.A -> TableAction.SELECT_ALL
        Key.D -> TableAction.FINISH
        Key.F -> TableAction.FILTER
        Key.O -> TableAction.OPEN
        Key.DirectionRight -> TableAction.LATER
        Key.DirectionLeft -> TableAction.EARLIER
        Key.Enter, Key.NumPadEnter -> if (shift) TableAction.NEW_PART else TableAction.NEW
        else -> null
    }
    else -> when (key) {
        Key.DirectionUp -> if (shift) TableAction.EXTEND_UP else TableAction.UP
        Key.DirectionDown -> if (shift) TableAction.EXTEND_DOWN else TableAction.DOWN
        Key.DirectionLeft -> TableAction.LEFT
        Key.DirectionRight -> TableAction.RIGHT
        Key.Tab -> if (shift) TableAction.LEFT else TableAction.RIGHT
        Key.MoveHome -> TableAction.ROW_START
        Key.MoveEnd -> TableAction.ROW_END
        Key.Enter, Key.NumPadEnter, Key.F2 -> TableAction.EDIT
        Key.Spacebar -> TableAction.SELECT
        Key.Escape -> TableAction.CLEAR
        Key.Insert -> TableAction.NEW
        else -> null
    }
}

internal enum class EditAction { COMMIT_DOWN, COMMIT_RIGHT, COMMIT_LEFT, CANCEL }

/** What a key does in a cell being typed in; null leaves it to the text field. With [lines],
 * Shift+Enter is a new line. */
internal fun editAction(key: Key, shift: Boolean, lines: Boolean): EditAction? = when (key) {
    Key.Enter, Key.NumPadEnter -> EditAction.COMMIT_DOWN.takeUnless { lines && shift }
    Key.Tab -> if (shift) EditAction.COMMIT_LEFT else EditAction.COMMIT_RIGHT
    Key.Escape -> EditAction.CANCEL
    else -> null
}

/** The cell with the keyboard: a row by its key, and the task there. */
internal data class TableCursor(val row: String = "", val task: String = "", val column: TableColumn = TableColumn.TITLE)

/** [cursor] on a row of [rows]: its own, else the same task elsewhere, else the row at [last]. */
internal fun settled(cursor: TableCursor, rows: List<TableRow>, last: Int): TableCursor {
    val row = rows.firstOrNull { it.key == cursor.row && it.task.id == cursor.task }
        ?: rows.firstOrNull { it.task.id == cursor.task }
        ?: rows.getOrNull(last.coerceIn(0, maxOf(0, rows.lastIndex)))
        ?: return cursor
    return cursor.copy(row = row.key, task = row.task.id)
}

internal fun moved(cursor: TableCursor, action: TableAction, rows: List<TableRow>): TableCursor {
    val columns = TableColumn.values()
    val at = rows.indexOfFirst { it.key == cursor.row }.coerceAtLeast(0)
    fun row(index: Int) = rows.getOrNull(index.coerceIn(0, maxOf(0, rows.lastIndex)))
        ?.let { cursor.copy(row = it.key, task = it.task.id) } ?: cursor
    fun column(index: Int) = cursor.copy(column = columns[index.coerceIn(0, columns.lastIndex)])
    return when (action) {
        TableAction.UP, TableAction.EXTEND_UP -> row(at - 1)
        TableAction.DOWN, TableAction.EXTEND_DOWN -> row(at + 1)
        TableAction.LEFT -> column(cursor.column.ordinal - 1)
        TableAction.RIGHT -> column(cursor.column.ordinal + 1)
        TableAction.ROW_START -> column(0)
        TableAction.ROW_END -> column(columns.lastIndex)
        else -> cursor
    }
}

/** The tasks of the rows from [anchor] to [to], both rows by key. */
internal fun rowsBetween(rows: List<TableRow>, anchor: String, to: String): Set<String> {
    val a = rows.indexOfFirst { it.key == anchor }
    val b = rows.indexOfFirst { it.key == to }
    if (b < 0) return emptySet()
    val from = if (a < 0) b else a
    return rows.subList(minOf(from, b), maxOf(from, b) + 1).mapTo(LinkedHashSet()) { it.task.id }
}

/** What a change at [cursor] is made to: every selected row on show when its own is one of them,
 * else its own alone. */
internal fun targets(cursor: TableCursor, selected: Set<String>, rows: List<TableRow>): List<String> {
    if (rows.none { it.task.id == cursor.task }) return emptyList()
    if (cursor.task !in selected) return listOf(cursor.task)
    return rows.map { it.task.id }.filter { it in selected }.distinct()
}
