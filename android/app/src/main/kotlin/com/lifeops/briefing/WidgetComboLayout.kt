package com.lifeops.briefing

import com.lifeops.briefing.daily.NewsItem
import androidx.compose.ui.unit.DpSize
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.scheduling.DueBadges
import com.lifeops.briefing.data.GymRing
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.WidgetDisplayConfig
import com.lifeops.briefing.data.WidgetSection
import com.lifeops.briefing.ui.SoloStatPresentation
import com.lifeops.briefing.ui.gymFallbackStatPresentation

// The combo and strip presets as a tree of equally weighted rows and columns,
// drawn by WidgetCombo.kt on the home screen and WidgetPreview.kt on setup.

internal enum class ComboLayout { COMPACT_2X2, MEDIUM_3X2, STRIP_4X1, WIDE_4X2, TALL_4X3 }

internal fun comboLayoutFor(size: DpSize): ComboLayout = when {
    // Samsung can report a visually 2x2 placement at the 180dp formula
    // boundary, so keep compact inclusive with a little tolerance.
    size.width.value <= 190f -> ComboLayout.COMPACT_2X2
    size.width.value < 250f -> ComboLayout.MEDIUM_3X2
    // Too short to stack two cells in a column (the "LifeOps Strip" 4x1
    // preset): one full-height row.
    size.height.value < 90f -> ComboLayout.STRIP_4X1
    size.height.value < 180f -> ComboLayout.WIDE_4X2
    else -> ComboLayout.TALL_4X3
}

// A single launcher row is often about 100-120dp on a phone, well over the
// 56dp the provider asks for, and too short to share with a second row. Two
// rows come out far taller than this.
private const val STRIP_TALL_MIN_HEIGHT = 130

internal fun stripHasRoomForEventsRow(placedHeightDp: Float): Boolean = placedHeightDp >= STRIP_TALL_MIN_HEIGHT

internal const val COMBO_EVENTS_SHOWN = 3

/** The shortest a stat cell can be and show its figure over its status. */
private const val MIN_CELL_DP = 50

internal data class ComboCell(
    val section: WidgetSection,
    val stat: SoloStatPresentation? = null,
    val gymRing: GymRing? = null,
    val gymCompleted: Int? = null,
    val gymTarget: Int? = null,
    val appPackage: String = "",
    val compact: Boolean = false,
    val headline: NewsItem? = null,
)

/** The cells with something to show, in the configured order. [temperatureF]
 * is null when there is no weather. */
internal fun comboCells(
    state: BriefingState, nextTasks: NextTasksState, config: WidgetDisplayConfig, layout: ComboLayout,
    ruleLabels: Map<String, String>, cadence: SocialCadence, temperatureF: Int?, headline: NewsItem? = null,
    badges: DueBadges = DueBadges(),
): List<ComboCell> {
    val compactCells = layout != ComboLayout.TALL_4X3
    val socialItems = socialItems(state, ruleLabels, cadence)
    val sections = config.sectionOrder.filter {
        it !in config.hiddenSections && it in WidgetDisplayConfig.COMBO_GRID_SUPPORTED_SECTIONS
    }
    return buildList {
        for (section in sections) {
            when (section) {
                WidgetSection.GYM_RING -> when {
                    layout == ComboLayout.COMPACT_2X2 && nextTasks.gymRing != null ->
                        add(ComboCell(section, stat = gymStatPresentation(nextTasks.gymRing!!, ruleLabels["gym"])
                            .copy(secondary = gymBlocks(nextTasks.gymRing!!.gymLast7d, nextTasks.gymRing!!.gymTarget)),
                            appPackage = config.gymAppPackage, compact = true))
                    nextTasks.gymRing != null -> add(ComboCell(section, gymRing = nextTasks.gymRing,
                        appPackage = config.gymAppPackage))
                    layout == ComboLayout.COMPACT_2X2 && state.gymLast7d != null && state.gymTarget != null ->
                        add(ComboCell(section, stat = gymFallbackStatPresentation(state.gymLast7d!!, state.gymTarget!!)
                            .copy(secondary = gymBlocks(state.gymLast7d!!, state.gymTarget!!)),
                            appPackage = config.gymAppPackage, compact = true))
                    state.gymLast7d != null && state.gymTarget != null ->
                        add(ComboCell(section, gymCompleted = state.gymLast7d, gymTarget = state.gymTarget,
                            appPackage = config.gymAppPackage))
                }
                WidgetSection.MONEY_TILE -> (state.discretionaryCurrentDollars ?: state.discretionaryDollars)?.let {
                    add(ComboCell(section,
                        moneyStat(it, state, config.moneyDisplayMode, config.ynabCategoryName, compact = compactCells),
                        appPackage = config.moneyAppPackage))
                }
                WidgetSection.COURSEWORK_TILE -> state.courseworkHoursNext7d?.let {
                    add(ComboCell(section, courseworkStatPresentation(it, tileSeverity(section, state))))
                }
                WidgetSection.SLEEP_TILE -> state.sleepMinutes?.let {
                    add(ComboCell(section, sleepStatPresentation(it)))
                }
                WidgetSection.SOCIAL -> socialStatPresentation(socialItems, compact = compactCells)?.let {
                    add(ComboCell(section, it))
                }
                WidgetSection.WEATHER -> if (temperatureF != null) add(ComboCell(section,
                    appPackage = config.weatherAppPackage, compact = compactCells))
                // The upcoming cell: tasks and events, and the due counts. Without any, the tall grid's
                // holds nudges when no stat would lose its place.
                WidgetSection.NOTABLE_EVENTS -> if (state.notableEvents.isNotEmpty() ||
                    nextTasks.events.isNotEmpty() || nextTasks.tasks.isNotEmpty() || !badges.none ||
                    (layout == ComboLayout.TALL_4X3 && !config.stripLayout && state.nudges.isNotEmpty() &&
                        sections.size <= 5)
                ) add(ComboCell(section))
                WidgetSection.NEWS -> headline?.takeIf { config.showsHeadline }
                    ?.let { add(ComboCell(section, headline = it)) }
                else -> Unit
            }
        }
    }
}

/** The first [count] cells, the upcoming one among them however far down the order it is. */
private fun List<ComboCell>.takeWithUpcoming(count: Int): List<ComboCell> {
    val taken = take(count)
    val upcoming = firstOrNull { it.section == WidgetSection.NOTABLE_EVENTS }
    return if (upcoming == null || upcoming in taken) taken else taken.dropLast(1) + upcoming
}

/** The tight layout's three cells: what is coming, then a headline, which was asked for, then
 * weather, money and gym. */
private fun compactTwoByTwoCells(cells: List<ComboCell>): List<ComboCell> {
    val preferred = listOfNotNull(
        cells.firstOrNull { it.section == WidgetSection.NOTABLE_EVENTS },
        cells.firstOrNull { it.section == WidgetSection.NEWS },
        cells.firstOrNull { it.section == WidgetSection.WEATHER },
        cells.firstOrNull { it.section == WidgetSection.MONEY_TILE },
        cells.firstOrNull { it.section == WidgetSection.GYM_RING },
    )
    return (preferred + cells.filter { it !in preferred })
        .distinct()
        .take(3)
}

/** Everything in a [Row] or [Column] shares it equally, with a small gap between. */
internal sealed interface ComboNode {
    data class Cell(val cell: ComboCell) : ComboNode
    data class Row(val children: List<ComboNode>) : ComboNode
    data class Column(val children: List<ComboNode>) : ComboNode
}

internal data class ComboBoard(
    /** Side by side across the card, or across its top when [eventRow]. */
    val row: List<ComboNode>,
    /** A strip's second line: the next event, or else a nudge. */
    val eventRow: Boolean = false,
)

private fun rowOf(cells: List<ComboCell>) = ComboNode.Row(cells.map(ComboNode::Cell))
private fun columnOf(cells: List<ComboCell>) = ComboNode.Column(cells.map(ComboNode::Cell))

/** Two columns, the second only when there is something for it. */
private fun twoColumns(cells: List<ComboCell>, leftCount: Int): List<ComboNode> =
    listOfNotNull(
        columnOf(cells.take(leftCount)),
        cells.drop(leftCount).takeIf { it.isNotEmpty() }?.let(::columnOf),
    )

/** One line of cells with the weather twice as wide as each other one. Glance
 * only has equal weights, so that is two nested even splits. */
private fun stripRow(cells: List<ComboCell>): List<ComboNode> {
    val weather = cells.firstOrNull { it.section == WidgetSection.WEATHER }
    val others = cells.filter { it.section != WidgetSection.WEATHER }
    return listOfNotNull(weather?.let(ComboNode::Cell), others.takeIf { it.isNotEmpty() }?.let(::rowOf))
}

/** The tall grid: two to a row, or, with an event cell, a row of two over a
 * column of two beside the events. */
private fun tallGrid(cells: List<ComboCell>, heightDp: Float): ComboNode {
    val events = cells.firstOrNull { it.section == WidgetSection.NOTABLE_EVENTS }
    val others = cells.filter { it.section != WidgetSection.NOTABLE_EVENTS }
    if (events == null) return ComboNode.Column(others.take(6).chunked(2).map(::rowOf))
    val top = others.take(2)
    // A quarter of a short card holds no figure whole, so one cell gets the half.
    val lower = others.drop(2).take(if (heightDp / 4 >= MIN_CELL_DP) 2 else 1)
    return ComboNode.Column(
        listOfNotNull(
            top.takeIf { it.isNotEmpty() }?.let(::rowOf),
            ComboNode.Row(listOfNotNull(lower.takeIf { it.isNotEmpty() }?.let(::columnOf), ComboNode.Cell(events))),
        ),
    )
}

/**
 * Where [cells] go at [placedSize], or null when there is nothing to draw.
 * The strip presets are one row plus, when tall enough, the next event; the
 * two differ only in their default height, so this goes by the placed size.
 */
internal fun comboBoard(
    cells: List<ComboCell>, placedSize: DpSize, stripLayout: Boolean, hasNudges: Boolean,
): ComboBoard? {
    if (cells.isEmpty() && !(stripLayout && hasNudges)) return null
    if (stripLayout) {
        val top = cells.filter { it.section != WidgetSection.NOTABLE_EVENTS }
        val hasSecondRow = top.size != cells.size || hasNudges
        // With no cells to squeeze, the line takes the whole strip at any height.
        val eventRow = hasSecondRow && (top.isEmpty() || stripHasRoomForEventsRow(placedSize.height.value))
        return ComboBoard(stripRow(top), eventRow)
    }
    return ComboBoard(
        when (comboLayoutFor(placedSize)) {
            ComboLayout.COMPACT_2X2 -> {
                val compact = compactTwoByTwoCells(cells)
                val top = compact.firstOrNull()
                if (top == null) emptyList() else listOf(
                    ComboNode.Column(
                        listOfNotNull(ComboNode.Cell(top), compact.drop(1).takeIf { it.isNotEmpty() }?.let(::rowOf)),
                    ),
                )
            }
            ComboLayout.MEDIUM_3X2 -> twoColumns(cells.takeWithUpcoming(3), leftCount = 2)
            ComboLayout.STRIP_4X1 -> stripRow(cells.takeWithUpcoming(4))
            ComboLayout.WIDE_4X2 -> twoColumns(cells.takeWithUpcoming(4), leftCount = 2)
            ComboLayout.TALL_4X3 -> listOf(tallGrid(cells, placedSize.height.value))
        },
    )
}

/** The sessions as text, for a cell too small to hold a ring. */
private fun gymBlocks(done: Int, target: Int): String? =
    gymSegments(done, target)?.joinToString("") { if (it) "■" else "□" }
