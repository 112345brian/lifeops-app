package com.lifeops.briefing

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.data.AttentionReason
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.GymRing
import com.lifeops.briefing.data.MoneyDisplayMode
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.WeatherInfo
import com.lifeops.briefing.data.WidgetDisplayConfig
import com.lifeops.briefing.data.WidgetSection
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.sqrt
import com.lifeops.briefing.ui.SoloStatPresentation
import com.lifeops.briefing.ui.moneyStatPresentation

// What the widget shows and where, with no Glance or Compose UI in it. The
// home screen widget and the setup screen's preview both draw from this.

/** The three layouts BriefingContent renders, keyed to how much room the
 * placed widget actually has (see BriefingWidget.sizeMode). A user can
 * resize this widget down well below its 4x3 target. */
internal enum class WidgetSizeBucket { SMALL, MEDIUM, LARGE }

private val SMALL_SIZE = DpSize(130.dp, 100.dp)
private val MEDIUM_SIZE = DpSize(250.dp, 150.dp)
private val LARGE_SIZE = DpSize(250.dp, 250.dp)

// Height AND width, not height alone -- a launcher that grants a narrow but
// tall footprint (confirmed on Smart Launcher, which computes its own cell
// pitch independent of the *_widget_info.xml declarations) used to read as
// MEDIUM/LARGE purely because it was tall enough, and the fixed-width tile row
// silently clipped whatever did not fit. The more constrained axis wins.
internal fun bucketFor(size: DpSize): WidgetSizeBucket {
    val heightBucket = when {
        size.height < MEDIUM_SIZE.height -> WidgetSizeBucket.SMALL
        size.height < LARGE_SIZE.height -> WidgetSizeBucket.MEDIUM
        else -> WidgetSizeBucket.LARGE
    }
    val widthBucket = when {
        size.width < SMALL_SIZE.width -> WidgetSizeBucket.SMALL
        size.width < MEDIUM_SIZE.width -> WidgetSizeBucket.MEDIUM
        else -> WidgetSizeBucket.LARGE
    }
    return minOf(heightBucket, widthBucket)
}

/** Computes the actual type/icon scale from the placed widget footprint.
 * [WidgetDisplayConfig.scale] remains a user adjustment around the automatic
 * base, not a hidden product default. */
internal fun effectiveWidgetScale(
    size: DpSize,
    config: WidgetDisplayConfig,
    solo: Boolean,
    comboGrid: Boolean = config.comboGrid,
): Float {
    val width = size.width.value.coerceAtLeast(1f)
    val height = size.height.value.coerceAtLeast(1f)
    val referenceArea = when {
        comboGrid -> 180f * 140f
        solo -> 95f * 95f
        else -> 220f * 150f
    }
    val areaScale = sqrt((width * height) / referenceArea)
    val narrowSpanLimit = min(width / 90f, height / 70f)
    val automaticScale = min(areaScale, narrowSpanLimit)
        .coerceIn(1.0f, WidgetDisplayConfig.MAX_SCALE)
    return (automaticScale * config.scale).coerceIn(
        WidgetDisplayConfig.MIN_SCALE,
        WidgetDisplayConfig.MAX_SCALE,
    )
}

/** [sp] at the widget's scale, never under the smallest readable text. */
internal fun scaledSp(sp: Float, scale: Float): Float = maxOf(WIDGET_MIN_TEXT_SP, sp * scale)

// ---- Sections ----

/** Tiles that share a row when they are adjacent in
 * [WidgetDisplayConfig.sectionOrder]; reordering one away from the others puts
 * it on its own row. */
internal val TILE_SECTIONS = setOf(
    WidgetSection.GYM_RING, WidgetSection.MONEY_TILE, WidgetSection.COURSEWORK_TILE, WidgetSection.SLEEP_TILE,
)

/** Sections allowed at the SMALL bucket, so the single-stat Weather, Social and
 * Events presets can shrink to Android's real minimum footprint. Each of those
 * picks its own compact form. */
private val SMALL_BUCKET_ALLOWED = TILE_SECTIONS + WidgetSection.SOCIAL + WidgetSection.WEATHER + WidgetSection.NOTABLE_EVENTS

/** Collapses a visible section order into render units: a contiguous run of
 * [TILE_SECTIONS] is one group (one shared row); everything else is alone. */
internal fun groupSectionsForRendering(visibleOrder: List<WidgetSection>): List<List<WidgetSection>> {
    val groups = mutableListOf<MutableList<WidgetSection>>()
    for (section in visibleOrder) {
        val lastGroup = groups.lastOrNull()
        if (section in TILE_SECTIONS && lastGroup != null && lastGroup.last() in TILE_SECTIONS) {
            lastGroup.add(section)
        } else {
            groups.add(mutableListOf(section))
        }
    }
    return groups
}

internal data class SectionPlan(
    /** The badge and its header row. Hidden with the severity dots. */
    val showBadge: Boolean,
    /** Severity dots sit on the badge's own row, only when left first. */
    val dotsInline: Boolean,
    /** The sections drawn below the header, in order. */
    val sections: List<WidgetSection>,
) {
    val groups: List<List<WidgetSection>> get() = groupSectionsForRendering(sections)
}

/** [bucket] is the placed size; null shows every section the user left on. */
internal fun sectionPlan(
    order: List<WidgetSection>, hidden: Set<WidgetSection>, bucket: WidgetSizeBucket? = null,
): SectionPlan {
    // Hide-filtered first, THEN check what's first -- a hidden section ahead
    // of the dots must not defeat the inline rule.
    val visible = order.filter { it !in hidden }
    val dotsInline = visible.firstOrNull() == WidgetSection.SEVERITY_DOTS
    return SectionPlan(
        showBadge = WidgetSection.SEVERITY_DOTS !in hidden,
        dotsInline = dotsInline,
        sections = visible.filter { section ->
            !(section == WidgetSection.SEVERITY_DOTS && dotsInline) &&
                (bucket != WidgetSizeBucket.SMALL || section in SMALL_BUCKET_ALLOWED)
        },
    )
}

// ---- How many rows each list gets ----

// A finger's worth: each row has a tick, and a ticked one an Undo.
internal const val TASK_ROW_HEIGHT_DP = WIDGET_TOUCH_DP
internal const val MIN_TASKS_SHOWN = 3
internal const val MIN_EVENTS_SHOWN = 2
internal const val EVENTS_HARD_CEILING = 5  // matches today_events_input(n=5)'s own server-side cap

// Glance allows 10 direct children per container: a header, 8 rows and the
// overflow line. More crashes silently on a real device.
internal const val MAX_TASKS_HARD_CEILING = 8

/** The height of one line of [sp] text. Glance cannot measure, so this is an estimate. */
internal fun lineDp(sp: Float, fontScale: Float = 1f): Int = ceil(sp * fontScale * 1.3f).toInt()

/** What one section needs. A list ([items] above zero) also has rows and, when cut short, a "+N more" line. */
internal data class Block(
    val fixedDp: Int,
    /** A smaller drawing of the same section, used when the full one does not fit. */
    val compactDp: Int? = null,
    val rowDp: Int = 0,
    val items: Int = 0,
    val minRows: Int = 0,
    val maxRows: Int = 0,
    val overflowDp: Int = 0,
    /** Room held for this block before earlier ones take any. */
    val keptDp: Int = 0,
) {
    fun listDp(rows: Int) = fixedDp + rows * rowDp + if (rows < items) overflowDp else 0
}

internal data class Fit(val rows: Int = 0, val compact: Boolean = false)

internal data class Fitted(val fits: List<Fit?>, val spareDp: Int)

/** Gives [availableDp] to [blocks] in order. One that does not fit is dropped whole (null), never
 * clipped: the launcher cuts off whatever overflows. Lists start at [Block.minRows], or fewer
 * if that is all there is room for, then take what is left a row at a time. */
internal fun fitBlocks(availableDp: Int, blocks: List<Block>): Fitted {
    var left = availableDp
    val fits = blocks.mapIndexed { index, block ->
        val open = left - blocks.drop(index + 1).sumOf { it.keptDp }
        if (block.items > 0) {
            val most = minOf(block.minRows, block.maxRows, block.items)
            (most downTo 1).firstOrNull { block.listDp(it) <= open }?.let { left -= block.listDp(it); Fit(rows = it) }
        } else if (block.fixedDp <= open) {
            left -= block.fixedDp
            Fit()
        } else {
            block.compactDp?.takeIf { it <= open }?.let { left -= it; Fit(compact = true) }
        }
    }.toMutableList()
    var grew = true
    while (grew) {
        grew = false
        blocks.forEachIndexed { i, block ->
            val rows = fits[i]?.rows ?: return@forEachIndexed
            if (block.items == 0 || rows >= minOf(block.maxRows, block.items)) return@forEachIndexed
            val more = block.listDp(rows + 1) - block.listDp(rows)
            if (more > left) return@forEachIndexed
            left -= more
            fits[i] = Fit(rows = rows + 1)
            grew = true
        }
    }
    return Fitted(fits, left.coerceAtLeast(0))
}

// ---- What each tile says ----

/** One severity dot per domain, in attention.py's priority order. */
internal val DOT_DOMAIN_ORDER = listOf("coursework", "system", "money", "gym")
internal val SEVERITY_RANK = mapOf("ok" to 0, "watch" to 1, "risk" to 2, "fucked" to 3)

/** Worst severity per domain across [reasons]. */
internal fun worstSeverityByDomain(reasons: List<AttentionReason>): Map<String, String> {
    val worstByDomain = mutableMapOf<String, String>()
    for (r in reasons) {
        val rank = SEVERITY_RANK[r.severity] ?: continue
        val currentRank = SEVERITY_RANK[worstByDomain[r.domain]] ?: -1
        if (rank > currentRank) {
            worstByDomain[r.domain] = r.severity
        }
    }
    return worstByDomain
}

/** The colour a tile is filled with, looked up from the engine that owns the
 * severity rather than re-deriving its thresholds. Gym has none. */
internal fun tileSeverity(section: WidgetSection, state: BriefingState): String? = when (section) {
    WidgetSection.MONEY_TILE -> state.reasons.firstOrNull { it.domain == "money" }?.severity
    WidgetSection.COURSEWORK_TILE -> state.reasons.firstOrNull { it.domain == "coursework" }?.severity
    WidgetSection.SLEEP_TILE -> state.sleepMinutes?.let(::sleepSeverity)
    else -> null
}

/** Whether a tile section has anything to show. */
internal fun hasTileData(section: WidgetSection, state: BriefingState, gymRing: GymRing?): Boolean = when (section) {
    WidgetSection.GYM_RING -> gymRing != null || (state.gymLast7d != null && state.gymTarget != null)
    WidgetSection.MONEY_TILE -> state.discretionaryDollars != null || state.discretionaryCurrentDollars != null
    WidgetSection.COURSEWORK_TILE -> state.courseworkHoursNext7d != null
    WidgetSection.SLEEP_TILE -> state.sleepMinutes != null
    else -> false
}

/** The money tile for the chosen YNAB category, or the plain balance. [dollars]
 * is what is left after plans. */
internal fun moneyStat(
    dollars: Int, state: BriefingState, displayMode: MoneyDisplayMode, categoryName: String, compact: Boolean,
): SoloStatPresentation {
    val category = state.ynabCategoryBalances.firstOrNull { it.name.equals(categoryName, ignoreCase = true) }
    val stat = moneyStatPresentation(
        dollars, tileSeverity(WidgetSection.MONEY_TILE, state), state.discretionaryTodayDollars,
        currentDollars = category?.dollars ?: state.discretionaryCurrentDollars,
        compact = compact, displayMode = displayMode, currentLabel = category?.name ?: "YNAB",
    )
    val asOf = state.moneyAsOfEpochMillis ?: return stat
    return stat.copy(label = "${stat.label} · ${moneyAge(asOf, System.currentTimeMillis()).uppercase()}")
}

/** Weather from the freshest source: the phone's own reading, then the last
 * fetch, then the daily briefing. */
internal fun widgetWeather(phone: WeatherInfo?, nextTasks: NextTasksState?, state: BriefingState): WeatherInfo {
    val live = phone ?: nextTasks?.weather
    return WeatherInfo(
        temperatureF = live?.temperatureF ?: state.temperatureF,
        highF = live?.highF ?: state.weatherHighF,
        lowF = live?.lowF ?: state.weatherLowF,
        condition = live?.condition ?: state.weatherCondition,
    )
}
