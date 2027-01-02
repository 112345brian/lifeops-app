package com.lifeops.briefing

import android.content.res.Resources
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.WidgetDisplayConfig
import com.lifeops.briefing.data.WidgetSection
import kotlin.math.ceil

/** Text with no size of its own. */
internal const val DEFAULT_SP = 14f

/** The padding a sign gains once it has nudges and nothing else. */
internal const val NUDGE_BOX_DP = 16

/** Read from the system's resources: a widget composition does not always have a context. */
internal fun systemFontScale(): Float = Resources.getSystem().configuration.fontScale

private fun notableRowDp(scale: Float, fontScale: Float) =
    8 + lineDp(scaledSp(NOTABLE_TITLE_SP, scale), fontScale) + lineDp(scaledSp(NOTABLE_WHEN_SP, scale), fontScale)

/** Rows a widget that holds only the events has room for. */
internal fun soloEventRows(heightDp: Int, scale: Float, fontScale: Float): Int =
    ((heightDp - 16 - 2 * lineDp(DEFAULT_SP, fontScale)) / notableRowDp(scale, fontScale))
        .coerceIn(1, EVENTS_HARD_CEILING)

/** A pair of finger-high rows and what is around them. */
internal const val TALL_PAIR_DP = 16 + 2 * TASK_ROW_HEIGHT_DP

/** The one list of tasks and events: finger-high rows where two fit, else lines. It keeps room for two. */
internal fun pairBlock(items: Int, tall: Boolean, scale: Float, fontScale: Float): Block {
    val block = Block(
        if (tall) 16 else 6,
        rowDp = if (tall) TASK_ROW_HEIGHT_DP else lineDp(scaledSp(DEFAULT_SP, scale), fontScale),
        items = items, minRows = 2, maxRows = MAX_TASKS_HARD_CEILING,
    )
    return block.copy(keptDp = block.listDp(minOf(2, items)))
}

/** How tall each section of the full widget comes out, from the sizes it draws with. */
internal class SectionHeights(
    private val state: BriefingState,
    private val nextTasks: NextTasksState,
    private val config: WidgetDisplayConfig,
    private val bucket: WidgetSizeBucket,
    private val solo: Boolean,
    private val scale: Float,
    private val fontScale: Float,
    private val widthDp: Int,
    private val hasWeather: Boolean,
    /** The events section that keeps a row beside the tasks, at any size but the smallest; null
     * when there are not both to show. */
    private val holder: WidgetSection? = null,
) {
    private fun line(sp: Float) = lineDp(sp, fontScale)
    private val large = bucket == WidgetSizeBucket.LARGE
    private val plain = line(DEFAULT_SP)

    fun of(group: List<WidgetSection>): Block {
        if (group.size > 1 || group.first() in TILE_SECTIONS) {
            val tallest = group.maxOf { tileDp(it, compact = false) }
            if (tallest == 0) return Block(0)
            return Block(4 + tallest, compactDp = 4 + group.maxOf { tileDp(it, compact = true) })
        }
        return when (group.first()) {
            // Two lines once there are more problems than one line holds.
            WidgetSection.SEVERITY_DOTS -> problemDomains(state.reasons)?.let {
                Block(4 + line(scaledSp(DOMAIN_FONT_SP, scale)) * if (it.count { c -> c == '·' } > 1) 2 else 1)
            } ?: Block(0)
            WidgetSection.BRIEFING_PARAGRAPH -> Block(if (large) paragraphDp(state.text) else 0)
            WidgetSection.TODAY_EVENTS -> if (!(large || holder == WidgetSection.TODAY_EVENTS) ||
                nextTasks.events.isEmpty()
            ) Block(0) else
                list(16 + line(HEADING_FONT_SP), plain, nextTasks.events.size, MIN_EVENTS_SHOWN, EVENTS_HARD_CEILING,
                    kept = holder == WidgetSection.TODAY_EVENTS)
            WidgetSection.NOTABLE_EVENTS -> when {
                !(large || solo || holder == WidgetSection.NOTABLE_EVENTS) -> Block(0)
                state.notableEvents.isEmpty() -> Block(16 + 2 * plain)
                else -> list(16 + plain, notableRowDp(scale, fontScale), state.notableEvents.size,
                    MIN_EVENTS_SHOWN, EVENTS_HARD_CEILING, kept = holder == WidgetSection.NOTABLE_EVENTS)
            }
            WidgetSection.UP_NEXT -> if (bucket == WidgetSizeBucket.SMALL || nextTasks.tasks.isEmpty()) Block(0) else
                list(16 + line(HEADING_FONT_SP), TASK_ROW_HEIGHT_DP, nextTasks.tasks.size, MIN_TASKS_SHOWN,
                    minOf(config.maxTasksOverride ?: MAX_TASKS_HARD_CEILING, MAX_TASKS_HARD_CEILING),
                    kept = holder != null)
            WidgetSection.WEATHER -> if (!hasWeather) Block(0) else Block(
                fixedDp = weatherDp(bucket == WidgetSizeBucket.SMALL), compactDp = weatherDp(true))
            WidgetSection.SOCIAL -> if (state.partnerDaysSince == null && state.friendDaysSince == null) Block(0) else
                Block(16 + line(widgetSp(SOCIAL_VALUE_SP, scale)) + line(widgetSp(SOCIAL_NEXT_SP, scale)),
                    compactDp = 16 + line(widgetSp(SOCIAL_VALUE_SP, scale)))
            else -> Block(0)
        }
    }

    private fun list(fixed: Int, row: Int, items: Int, min: Int, max: Int, kept: Boolean = false) =
        Block(fixed, rowDp = row, items = items, minRows = min, maxRows = max, overflowDp = plain)
            .let { if (kept) it.copy(keptDp = it.listDp(1)) else it }

    private fun tileDp(section: WidgetSection, compact: Boolean): Int = when {
        !hasTileData(section, state, nextTasks.gymRing) -> 0
        // The word under the ring keeps its size when the ring cannot shrink any further.
        section == WidgetSection.GYM_RING -> if (nextTasks.gymRing == null) plain + 6 else
            maxOf((BASE_GYM_RING_SIZE_DP * scale).toInt(), GYM_RING_MIN_DP.toInt() + line(widgetSp(WIDGET_MIN_TEXT_SP, scale)))
        else -> 10 + line(widgetSp(BASE_TILE_VALUE_SP, scale)) +
            if (compact) 0 else line(widgetSp(TILE_CAPTION_SP, scale)) * if (staleMoney(section)) 2 else 1
    }

    /** A stale money figure has its age on a line of its own. */
    private fun staleMoney(section: WidgetSection): Boolean = section == WidgetSection.MONEY_TILE &&
        agedLabel(moneyStat(state.discretionaryDollars ?: state.discretionaryCurrentDollars ?: 0, state,
            config.moneyDisplayMode, config.ynabCategoryName, compact = true).label).stale

    private fun weatherDp(compact: Boolean): Int {
        val temp = line((if (compact) COMPACT_WEATHER_TEMP_SP else BASE_WEATHER_TEMP_SP) * scale)
        val hilo = line(widgetSp(if (compact) COMPACT_WEATHER_HILO_SP else BASE_WEATHER_HILO_SP, scale))
        val icon = line((if (compact) COMPACT_WEATHER_ICON_SP else BASE_WEATHER_ICON_SP) * scale)
        val words = line(widgetSp(if (compact) COMPACT_WEATHER_CONDITION_SP else BASE_WEATHER_CONDITION_SP, scale))
        return 4 + (if (compact) 2 * COMPACT_WEATHER_PADDING_DP else 24) + maxOf(temp + hilo, icon + words)
    }

    /** Long lines wrap, at about half the type size to a character. */
    private fun paragraphDp(text: String?): Int {
        if (text == null) return 0
        val sp = scaledSp(BASE_PARAGRAPH_FONT_SP, scale)
        val perLine = ((widthDp - 16) / (sp * fontScale * 0.52f)).coerceAtLeast(1f)
        return text.split("\n").sumOf { if (it.isBlank()) 4 else ceil(paragraphLine(it).first.length / perLine).toInt() * line(sp) }
    }
}
