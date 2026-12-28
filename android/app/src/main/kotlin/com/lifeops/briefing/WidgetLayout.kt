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

internal const val LARGE_BASE_HEIGHT_DP = 250
internal const val TASK_ROW_HEIGHT_DP = 34
internal const val MIN_TASKS_SHOWN = 3
internal const val EVENT_ROW_HEIGHT_DP = 24  // plain single-line Text, no checkbox -- shorter than a task row
internal const val MIN_EVENTS_SHOWN = 2
internal const val EVENTS_HARD_CEILING = 5  // matches today_events_input(n=5)'s own server-side cap

// Glance/RemoteViews has no scrolling Column, so room for the freshness line is
// reserved below whatever dynamic lists are enabled.
internal const val STALE_INDICATOR_RESERVED_DP = 20

// Glance allows 10 direct children per container: a header, 8 rows and the
// overflow line. More crashes silently on a real device.
internal const val MAX_TASKS_HARD_CEILING = 8

/** One dynamic list section: TODAY_EVENTS, NOTABLE_EVENTS or UP_NEXT. */
internal data class DynamicListSpec(
    val section: WidgetSection,
    val itemCount: Int,
    val rowHeightDp: Int,
    val minShown: Int,
    val hardCeiling: Int,
)

/** Splits the height left after [LARGE_BASE_HEIGHT_DP] and the freshness line
 * across every enabled list at once, so they cannot jointly overflow. Each gets
 * its minShown first, then one row at a time in order, up to its ceiling and
 * item count. A rough heuristic: Glance has no layout measurement. */
internal fun allocateDynamicListCounts(
    heightDp: Int,
    specs: List<DynamicListSpec>,
    reserveForStaleIndicator: Boolean,
): Map<WidgetSection, Int> {
    if (specs.isEmpty()) return emptyMap()
    val reserved = if (reserveForStaleIndicator) STALE_INDICATOR_RESERVED_DP else 0
    // LARGE_BASE_HEIGHT_DP already holds each section's minShown rows -- do not
    // subtract them again here.
    var extraDp = (heightDp - LARGE_BASE_HEIGHT_DP - reserved).coerceAtLeast(0)

    // minShown is a target: a user's maxTasksOverride below it still wins.
    val counts = specs.associate { it.section to minOf(it.minShown, it.hardCeiling, it.itemCount) }.toMutableMap()
    var progressed = true
    while (extraDp > 0 && progressed) {
        progressed = false
        for (spec in specs) {
            val current = counts.getValue(spec.section)
            if (extraDp < spec.rowHeightDp) continue
            if (current >= spec.hardCeiling || current >= spec.itemCount) continue
            counts[spec.section] = current + 1
            extraDp -= spec.rowHeightDp
            progressed = true
        }
    }
    return counts.mapValues { (section, count) -> count.coerceAtMost(specs.first { it.section == section }.itemCount) }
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
