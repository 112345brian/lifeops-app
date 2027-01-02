package com.lifeops.briefing.board

import java.time.LocalDateTime
import java.time.LocalTime

/** When a widget showing [board] must be looked at again. */
object BoardSchedule {
    /**
     * The next instant after [moment] at which a time or event condition can flip. Conditions on
     * tasks, place, weather and scripts have no such instant: the periodic refresh catches them.
     */
    fun nextBoundary(board: Board, moment: Moment): LocalDateTime {
        val now = moment.now
        val today = now.toLocalDate()
        // Midnight moves days, dates and "today".
        val times = mutableListOf(today.plusDays(1).atStartOfDay())
        fun clock(at: LocalTime) {
            times += today.atTime(at)
            times += today.plusDays(1).atTime(at)
        }
        fun walk(condition: Condition?) {
            when (condition) {
                is Condition.Time -> { clock(condition.from); clock(condition.to) }
                is Condition.Event -> moment.events
                    .filter { it.title.contains(condition.title, ignoreCase = true) }
                    .forEach {
                        times += it.start.minusMinutes(condition.withinMinutes.toLong())
                        times += it.end ?: it.start.plusHours(1)
                    }
                is Condition.All -> condition.of.forEach(::walk)
                is Condition.Any -> condition.of.forEach(::walk)
                is Condition.Not -> walk(condition.of)
                else -> Unit
            }
        }
        moment.pushed.values.forEach { card -> card.until?.let { times += it } }
        board.scenes.filter { it.enabled }.forEach { scene ->
            walk(scene.condition)
            scene.blocks.forEach { block ->
                walk(block.showIf)
                // A calendar list drops an event when it ends.
                if (block.content is Block.Content.Calendar || block.content is Block.Content.Agenda) moment.events.forEach { times += it.end ?: it.start.plusHours(1) }
            }
        }
        return times.filter { it > now }.min()
    }

    /** How stale the network parts of [blocks] may get, in minutes; null when they need nothing. */
    fun refreshMinutes(blocks: List<Block>): Int? = blocks.mapNotNull {
        when (it.content) {
            is Block.Content.Commute -> 15
            is Block.Content.Weather -> 45
            is Block.Content.News -> 60
            else -> null
        }
    }.minOrNull()

    fun nextWake(board: Board, moment: Moment, showing: List<Block>): LocalDateTime {
        val boundary = nextBoundary(board, moment)
        val stale = refreshMinutes(showing)?.let { moment.now.plusMinutes(it.toLong()) } ?: return boundary
        return minOf(boundary, stale)
    }
}
