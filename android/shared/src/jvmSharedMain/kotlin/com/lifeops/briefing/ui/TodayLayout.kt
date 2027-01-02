package com.lifeops.briefing.ui

import com.lifeops.briefing.board.Block
import com.lifeops.briefing.board.Board
import com.lifeops.briefing.board.BoardResolver
import com.lifeops.briefing.board.Card
import com.lifeops.briefing.board.Fetched
import com.lifeops.briefing.board.Moment
import com.lifeops.briefing.board.TaskFilter
import com.lifeops.briefing.board.todayBoard
import java.time.LocalDate
import java.time.LocalDateTime

enum class TileKind { MONEY, GYM }

data class TodayTile(val kind: TileKind, val title: String)

data class TaskRow(val start: String?, val title: String, val id: String)

/** One part of Today under the sign. Which parts, in what order, comes from the Today board. */
sealed interface TodaySection {
    /** On a wide screen the lists sit on the left, the rest beside them. */
    val inMainColumn: Boolean get() = false

    data class Agenda(val title: String) : TodaySection {
        override val inMainColumn get() = true
    }

    data class Tasks(val title: String, val rows: List<TaskRow>) : TodaySection {
        override val inMainColumn get() = true
    }

    data class Tiles(val tiles: List<TodayTile>) : TodaySection

    data class Routines(val title: String, val filter: Block.Content.Habits) : TodaySection

    data class ComingUp(val title: String, val count: Int) : TodaySection

    data class Cards(val cards: List<Card>) : TodaySection {
        override val inMainColumn get() = true
    }
}

/**
 * [blocks], already past their conditions, as Today's parts. [cards] are the drawn cards of the
 * blocks Today has no rows of its own for, by position in [blocks].
 */
fun todaySections(blocks: List<Block>, moment: Moment, cards: Map<Int, List<Card>> = emptyMap()): List<TodaySection> {
    val sections = mutableListOf<TodaySection>()
    // Tiles that follow one another share a row.
    fun tile(kind: TileKind, title: String) {
        val row = sections.lastOrNull() as? TodaySection.Tiles
        if (row != null && row.tiles.none { it.kind == kind }) {
            sections[sections.lastIndex] = TodaySection.Tiles(row.tiles + TodayTile(kind, title))
        } else sections += TodaySection.Tiles(listOf(TodayTile(kind, title)))
    }
    blocks.forEachIndexed { index, block ->
        when (val c = block.content) {
            is Block.Content.Agenda -> sections += TodaySection.Agenda(block.title.ifBlank { "Today" })
            is Block.Content.Tasks -> {
                val rows = moment.tasks(c.filter)
                    .filter { it.title.contains(c.contains, ignoreCase = true) }
                    .sortedBy { it.start ?: it.due ?: LocalDateTime.MAX }
                    .mapNotNull { task ->
                        task.id?.let { TaskRow((task.start ?: task.due)?.toString(), task.title, it) }
                    }
                    .take(c.count)
                val title = block.title.ifBlank {
                    when (c.filter) {
                        TaskFilter.OVERDUE -> "Overdue"
                        TaskFilter.TODAY -> "Today's tasks"
                        TaskFilter.OPEN -> "Tasks"
                    }
                }
                if (rows.isNotEmpty()) sections += TodaySection.Tasks(title, rows)
            }
            Block.Content.Money -> tile(TileKind.MONEY, block.title.ifBlank { "Left to spend" })
            Block.Content.Gym -> tile(TileKind.GYM, block.title.ifBlank { "Gym" })
            is Block.Content.Habits -> sections += TodaySection.Routines(block.title.ifBlank { "Routines" }, c)
            is Block.Content.ComingUp ->
                sections += TodaySection.ComingUp(block.title.ifBlank { "Coming up" }, c.count)
            Block.Content.Weather, is Block.Content.Commute, is Block.Content.Calendar, is Block.Content.News,
            is Block.Content.Text, is Block.Content.Pushed, is Block.Content.Script,
            -> cards[index]?.takeIf { it.isNotEmpty() }?.let { sections += TodaySection.Cards(it) }
        }
    }
    return sections
}

/** The parts of [board] that show at [moment]. */
suspend fun resolveToday(
    board: Board,
    moment: Moment,
    resolver: BoardResolver = BoardResolver(),
    fetched: Fetched = Fetched(),
): List<TodaySection> {
    val blocks = resolver.active(board, moment).second
    val cards = blocks.indices.associateWith { resolver.cards(blocks[it], moment, fetched) }
    return todaySections(blocks, moment, cards)
}

/** What shows before the board is read, and where nobody can change it. */
fun defaultTodaySections(): List<TodaySection> =
    todaySections(todayBoard().scenes.flatMap { it.blocks }, Moment(LocalDateTime.now()))

/**
 * The routines a block lists. "Only those still due" keeps what was done today or skipped, so a
 * tick or a skip does not take the row away with its way back.
 */
fun routineRows(
    filter: Block.Content.Habits,
    lanes: List<RoutineLane>,
    today: LocalDate,
    gymTiled: Boolean,
): List<RoutineLane> = lanes
    .filter { !filter.dueOnly || it.due || it.lastDone == today || it.actions.onUnskip != null }
    .filter { it.title.contains(filter.contains, ignoreCase = true) }
    // Asked for by name it is listed all the same.
    .filterNot { gymTiled && it.id == "gym" && filter.contains.isBlank() }
    .take(filter.count)
