package com.lifeops.briefing.ui

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.ReorderableLazyListState
import sh.calvin.reorderable.rememberReorderableLazyListState

/** A line of the part of a task list that can be rearranged. */
sealed interface ListRow {
    val key: String

    data class Heading(val group: Int, val title: String) : ListRow {
        override val key: String get() = "heading:$group"
    }

    data class Open(val id: String) : ListRow {
        override val key: String get() = "open:$id"
    }
}

/** Where a drag left [moved]: the tasks now either side, and the heading over it. */
data class Drop(val moved: String, val above: String?, val below: String?, val group: Int)

/** The [Drop] that [rows] shows for [moved]. Above the first heading counts as under it. */
fun dropOf(rows: List<ListRow>, moved: String): Drop? {
    val at = rows.indexOfFirst { it is ListRow.Open && it.id == moved }
    if (at < 0) return null
    val before = rows.subList(0, at)
    val heading = before.lastOrNull { it is ListRow.Heading } ?: rows.firstOrNull { it is ListRow.Heading }
    return Drop(
        moved,
        (before.lastOrNull { it is ListRow.Open } as ListRow.Open?)?.id,
        (rows.drop(at + 1).firstOrNull { it is ListRow.Open } as ListRow.Open?)?.id,
        (heading as ListRow.Heading?)?.group ?: return null,
    )
}

class MovableRows internal constructor(
    /** As dragged so far. */
    val rows: List<ListRow>,
    internal val reorder: ReorderableLazyListState,
    internal val started: () -> Unit,
    internal val stopped: (String) -> Unit,
)

/** [rows] that can be dragged within [list]; [onDrop] is told only of a real move.
 * A new [revision] puts back a drag that was not kept. */
@Composable
fun rememberMovableRows(rows: List<ListRow>, list: LazyListState, revision: Int = 0, onDrop: (Drop) -> Unit): MovableRows {
    val haptics = LocalHapticFeedback.current
    // New rows from the data replace whatever was dragged.
    var dragged by remember(rows, revision) { mutableStateOf(rows) }
    val given by rememberUpdatedState(rows)
    val latest = rememberUpdatedState(dragged)
    val drop by rememberUpdatedState(onDrop)
    val set by rememberUpdatedState({ next: List<ListRow> -> dragged = next })
    val reorder = rememberReorderableLazyListState(list) { from, to ->
        val next = latest.value.toMutableList()
        val source = next.indexOfFirst { it.key == from.key }
        val target = next.indexOfFirst { it.key == to.key }
        if (source >= 0 && target >= 0) {
            next.add(target, next.removeAt(source))
            set(next)
            haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
        }
    }
    return MovableRows(
        dragged, reorder,
        started = { haptics.performHapticFeedback(HapticFeedbackType.LongPress) },
        stopped = { id ->
            val now = dropOf(latest.value, id)
            if (now != null && now != dropOf(given, id)) drop(now)
        },
    )
}

/** Each task row puts the given modifier on itself: holding it picks the row up,
 * and a swipe still does what a swipe did. */
fun LazyListScope.movableRows(
    movable: MovableRows,
    heading: @Composable (ListRow.Heading) -> Unit,
    row: @Composable (id: String, handle: Modifier) -> Unit,
) {
    items(movable.rows, key = { it.key }) { line ->
        ReorderableItem(movable.reorder, key = line.key) { dragging ->
            when (line) {
                is ListRow.Heading -> heading(line)
                is ListRow.Open -> row(
                    line.id,
                    Modifier.shadow(if (dragging) 8.dp else 0.dp).longPressDraggableHandle(
                        onDragStarted = { movable.started() },
                        onDragStopped = { movable.stopped(line.id) },
                    ),
                )
            }
        }
    }
}
