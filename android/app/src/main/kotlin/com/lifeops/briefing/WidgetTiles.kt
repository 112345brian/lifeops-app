package com.lifeops.briefing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceModifier
import androidx.glance.LocalSize
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.GymRing
import com.lifeops.briefing.data.MoneyDisplayMode
import com.lifeops.briefing.data.WidgetDisplayConfig
import com.lifeops.briefing.data.WidgetSection
import com.lifeops.briefing.ui.SoloStatPresentation
import com.lifeops.briefing.ui.MONEY_SOLO_OK_ACCENT

internal val COLOR_WARN = Color(0xFFA8641F)

internal const val TILE_CAPTION_SP = WIDGET_MIN_TEXT_SP

internal const val BASE_TILE_VALUE_SP = 18f

/** A text size at the user's scale, never under the smallest the widgets draw. */
internal fun widgetSp(base: Float, scale: Float): Float = maxOf(WIDGET_MIN_TEXT_SP, base * scale)

/** "3h old" when the snapshot is stale and the widget is too small for [StaleIndicator], else null. */
@Composable
internal fun staleAge(): String? {
    val fetchedAt = LocalSnapshotFetchedAt.current ?: return null
    if (bucketFor(LocalSize.current) != WidgetSizeBucket.SMALL) return null
    if ((System.currentTimeMillis() - fetchedAt) / 60_000L < STALE_THRESHOLD_MINUTES) return null
    return "${relativeTime(fetchedAt).removeSuffix(" ago")} old"
}

/** A label's name, the age [moneyStat] put after it, and whether that age is stale. */
internal data class AgedLabel(val name: String, val age: String?, val stale: Boolean)

private val LABEL_AGE = Regex(""" · (\d+)([MHD])$""")

/** Splits "YNAB · 3H" so the age gets a line of its own and is never cut off with the name. */
internal fun agedLabel(label: String): AgedLabel {
    val match = LABEL_AGE.find(label) ?: return AgedLabel(label, null, false)
    val (count, unit) = match.destructured
    val minutes = count.toLong() * when (unit) { "D" -> 24 * 60L; "H" -> 60L; else -> 1L }
    return AgedLabel(label.substring(0, match.range.first), "$count${unit.lowercase()} old",
        minutes >= STALE_THRESHOLD_MINUTES)
}

/** One tile of the full widget's shared row: what it is over its figure, the same shape for
 * money, coursework and sleep so a row of them lines up. Filled by [severity], panel without one.
 * A money figure's age shows under it once stale. [compact] (no height for two lines) keeps one
 * line: the figure, with its word in front when [namedWhenCompact]. */
@Composable
internal fun StatTile(
    word: String, value: String, severity: String?, scale: Float,
    modifier: GlanceModifier = GlanceModifier, compact: Boolean = false, namedWhenCompact: Boolean = true,
) {
    val bg = when (severity) {
        "risk", "fucked" -> MONEY_TILE_RISK_BG
        "watch" -> MONEY_TILE_WATCH_BG
        else -> MONEY_SOLO_BG
    }
    val ink = ColorProvider(Sign.tileInk(severity))
    val aged = agedLabel(word)
    val small = TextStyle(fontWeight = FontWeight.Bold, fontSize = widgetSp(TILE_CAPTION_SP, scale).sp, color = ink)
    val big = TextStyle(fontWeight = FontWeight.Bold, fontSize = widgetSp(BASE_TILE_VALUE_SP, scale).sp, color = ink)
    Column(
        modifier = modifier
            .cornerRadius(WIDGET_INNER_RADIUS_DP.dp)
            .background(ColorProvider(bg))
            .padding(horizontal = 4.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (compact && namedWhenCompact) {
            Text(text = "${aged.name} $value", maxLines = 1, style = small)
        } else {
            if (!compact) Text(text = aged.name, maxLines = 1, style = small)
            Text(text = value, maxLines = 1, style = big)
            if (!compact && aged.stale) Text(text = aged.age.orEmpty(), maxLines = 1, style = small)
        }
    }
}

/** Shared skeleton for every "solo" single-stat card (label / big value /
 * bottom accent-colored status bar) -- SoloMoneyTile and SocialFocusTile
 * used to be two hand-copied ~50-line composables with identical layout
 * and only their label/value/status/accent computation actually differing
 * (confirmed 2026-07-14 code review; this is the exact WeatherSection/
 * CompactWeatherTile duplication mistake android/CLAUDE.md already
 * documents as a repeated-bug source -- "if you're about to write a
 * second version of an existing section for a different size, stop --
 * parameterize the existing one instead"). Callers compute their own
 * domain-specific label/value/status/accent and hand them here.
 *
 * Samsung's launcher can grant a visually narrow 1x1 surface even when
 * LocalSize reports a larger value. Typography stays conservative so a
 * value like "-$160" never wraps into two lines on the actual home
 * screen. */
@Composable
internal fun SoloStatCard(
    label: String, value: String, status: String, accent: Color, scale: Float, modifier: GlanceModifier,
    secondary: String? = null,
    valueSp: Float = 22f,
    // 0.dp from ComboGridContent -- rounded corners meeting at a shared
    // edge would leave a see-through gap, so a cell stays flat.
    cornerRadiusDp: Dp = WIDGET_OUTER_RADIUS_DP.dp,
    valueLines: Int = 1,
    /** The room there is, when it may be less than everything needs. Items that do not fit
     * are left out whole to keep the value from being cut. */
    heightDp: Float? = null,
    widthDp: Float? = null,
) {
    val fontScale = systemFontScale()
    fun line(sp: Float) = lineDp(sp, fontScale)
    // Without a cell of its own the card is the whole widget.
    val room = heightDp ?: LocalSize.current.height.value
    val wide = widthDp ?: LocalSize.current.width.value
    val aged = agedLabel(label)
    // A cell of a grid leaves the snapshot's age to the grid.
    val snapshotAge = if (heightDp == null) staleAge() else null
    val age = aged.age ?: snapshotAge
    val stale = if (aged.age != null) aged.stale else snapshotAge != null
    val valueSize = widgetSp(valueSp, scale)
    // Words a size up where all of it still fits.
    val smallLines = 2 + (if (age == null) 0 else 1) + (if (secondary == null) 0 else 1)
    val roomy = wide >= 80 && room >= smallLines * line(widgetSp(12f, scale)) + valueLines * line(valueSize) + 16
    val smallSp = widgetSp(if (roomy) 12f else WIDGET_MIN_TEXT_SP, scale)
    val small = line(smallSp)
    // Short of room, a second figure needs a smaller first one.
    val tight = room < small * (if (secondary == null) 2 else 3) + line(valueSize) + 13
    // A figure with no name says nothing, so the figure gives way to its label too.
    val crowded = tight && (secondary != null || room < line(valueSize) + small + 2)
    val shownValueSp = if (crowded) minOf(valueSize, widgetSp(14f, scale)) else valueSize
    var spare = room - line(shownValueSp) - 2
    fun take(height: Int): Boolean = (spare >= height).also { if (it) spare -= height }
    // In this order of need: a stale age, the label, the second figure, the status word, a fresh age.
    val showStale = age != null && stale && take(small)
    val showLabel = take(small)
    val showSecondary = secondary != null && take(small)
    val showWord = status.isNotEmpty() && take(small + 4)
    val showAge = showStale || (age != null && !stale && take(small))
    val statusPadding = if (showWord && take(6)) 5.dp else 2.dp
    // Only what needs attention gets a filled bar; all is well is just a word.
    val alert = accent != MONEY_SOLO_OK_ACCENT
    fun text(color: ColorProvider, sp: Float = smallSp) =
        TextStyle(fontWeight = FontWeight.Bold, fontSize = sp.sp, color = color, textAlign = TextAlign.Center)
    Column(
        modifier = modifier
            .cornerRadius(cornerRadiusDp)
            .background(ColorProvider(MONEY_SOLO_BG)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.Top,
    ) {
        Spacer(modifier = GlanceModifier.defaultWeight())
        Column(
            modifier = GlanceModifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showLabel) Text(text = aged.name, maxLines = 1, style = text(Sign.PanelMuted),
                modifier = GlanceModifier.fillMaxWidth())
            Text(
                text = value,
                maxLines = if (tight) 1 else valueLines,
                style = text(Sign.PanelInk, shownValueSp),
                modifier = GlanceModifier.fillMaxWidth().padding(top = if (tight) 0.dp else 2.dp),
            )
            if (showSecondary) Text(text = secondary.orEmpty(), maxLines = 1, style = text(Sign.PanelMuted),
                modifier = GlanceModifier.fillMaxWidth())
            if (showAge) Text(text = age.orEmpty(), maxLines = 1,
                style = text(if (stale) Sign.Time else Sign.PanelMuted),
                modifier = GlanceModifier.fillMaxWidth())
        }
        Spacer(modifier = GlanceModifier.defaultWeight())
        if (showWord) {
            Box(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .then(if (alert) GlanceModifier.background(ColorProvider(accent)) else GlanceModifier)
                    .padding(vertical = statusPadding),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = status,
                    maxLines = 1,
                    style = text(ColorProvider(if (alert) Color(0xFF171A20) else accent)),
                    modifier = GlanceModifier.fillMaxWidth(),
                )
            }
        } else if (alert) {
            // No room for the word: the colour still says something is wrong.
            Spacer(modifier = GlanceModifier.fillMaxWidth().height(2.dp).background(ColorProvider(accent)))
        }
    }
}

@Composable
internal fun SoloMoneyTile(stat: SoloStatPresentation, scale: Float, modifier: GlanceModifier) {
    SoloStatCard(label = stat.label, value = stat.value, status = stat.status,
        accent = stat.accent, scale = scale, modifier = modifier, secondary = stat.secondary)
}

/** Standalone "LifeOps Coursework" preset: same SoloStatCard shape Money
 * and Social's solo tiles already use (dark card, label + big value +
 * colored status bar), instead of the plain neutral emoji+number StatTile
 * this used to share with the standalone Sleep preset (confirmed
 * 2026-07-15: user wants all the standalone single-stat widgets to match).
 * severity comes from the same attention.compute() "coursework" domain
 * the money tile already reads for its own severity, so this can't disagree with
 * the engine that owns it. */
@Composable
internal fun SoloCourseworkTile(hours: Double, severity: String?, scale: Float, modifier: GlanceModifier) {
    val stat = courseworkStatPresentation(hours, severity)
    SoloStatCard(label = stat.label, value = stat.value, status = stat.status,
        accent = stat.accent, scale = scale, modifier = modifier)
}

/** Standalone "LifeOps Sleep" preset -- see [SoloCourseworkTile]'s
 * docstring for why this now uses SoloStatCard instead of the plain
 * StatTile it used to share with Coursework's solo widget. */
@Composable
internal fun SoloSleepTile(minutes: Int, scale: Float, modifier: GlanceModifier) {
    val stat = sleepStatPresentation(minutes)
    SoloStatCard(label = stat.label, value = stat.value, status = stat.status,
        accent = stat.accent, scale = scale, modifier = modifier)
}

/** Wraps a lone TileRow (e.g. a single-stat preset like "LifeOps Gym")
 * so it fills and centers in the widget's actual placed space instead of
 * hugging its own small content size in the top-left corner -- TileRow's
 * tiles are sized for sharing a row with 2-3 others on the full widget; as the
 * SOLE content of a standalone widget that left most of the widget's real
 * footprint as dead empty space (confirmed 2026-07-13,
 * live device: "it should take up the whole space of a 2x1 widget"). Only
 * applied when [solo] is true (badge hidden AND this is the only visible
 * section) -- a tile sharing space with siblings must keep its compact
 * fixed width. */
@Composable
internal fun SoloableTileRow(
    section: WidgetSection, state: BriefingState, gymRing: GymRing?, scale: Float, solo: Boolean,
    config: WidgetDisplayConfig, compact: Boolean = false,
) {
    val empty = when (section) {
        WidgetSection.MONEY_TILE -> "MONEY"
        WidgetSection.COURSEWORK_TILE -> "COURSEWORK"
        WidgetSection.SLEEP_TILE -> "SLEEP"
        else -> null
    }.takeUnless { hasTileData(section, state, gymRing) }
    if (solo && empty != null) {
        NoDataTile(empty, scale)
    } else if (solo) {
        Box(modifier = GlanceModifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            TileRow(listOf(section), state, gymRing, scale, expand = true, config = config)
        }
    } else {
        TileRow(listOf(section), state, gymRing, scale, config = config, compact = compact)
    }
}

/** A widget with nothing to show yet says so instead of being a blank rectangle. */
@Composable
internal fun NoDataTile(label: String, scale: Float) {
    SoloStatCard(label = label, value = "No data", status = "OPEN APP", accent = MONEY_SOLO_OK_ACCENT,
        scale = scale, modifier = GlanceModifier.fillMaxSize(), valueSp = 14f)
}

/** Renders a contiguous run of gym-ring/money/coursework as one shared row
 * (see [groupSectionsForRendering]) -- also used for a single tile shown
 * alone, when the user has reordered it away from the other two. Skips
 * emitting the row entirely if nothing in [sections] has data to show
 * (e.g. gym ring section present in order, but no gym data at all yet).
 * [expand] draws the solo card filling the widget -- only set true via
 * [SoloableTileRow] when this row is the widget's sole content; tiles sharing
 * a row split its width evenly. */
@Composable
internal fun TileRow(
    sections: List<WidgetSection>, state: BriefingState, gymRing: GymRing?, scale: Float, expand: Boolean = false,
    config: WidgetDisplayConfig, compact: Boolean = false,
) {
    val moneySeverity = tileSeverity(WidgetSection.MONEY_TILE, state)
    val courseworkSeverity = tileSeverity(WidgetSection.COURSEWORK_TILE, state)
    val sleepSev = tileSeverity(WidgetSection.SLEEP_TILE, state)
    if (sections.none { hasTileData(it, state, gymRing) }) return
    // fillMaxSize(), not just fillMaxWidth() -- a StatTile asked
    // to fillMaxHeight() has nothing to fill if ITS parent Row only ever
    // claimed fillMaxWidth(): the Row would just wrap to its own content
    // height regardless, same "background box doesn't actually fill"
    // pattern already hit and fixed for CompactWeatherTile and the gym
    // ring (confirmed 2026-07-14: "the discretionary budget thing should
    // be 1x1" surfaced this same gap for MONEY_TILE/COURSEWORK_TILE/
    // SLEEP_TILE, which none of the earlier fixes touched).
    val rowModifier = if (expand) GlanceModifier.fillMaxSize() else GlanceModifier.fillMaxWidth()

    Row(
        // A tile that IS the whole widget gets no top gap: the launcher rounds
        // the widget's bounds, so a panel starting lower has flat top corners.
        modifier = rowModifier.padding(top = if (expand) 0.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Tiles share what the ring leaves: fixed widths ran off a four-cell widget.
        val tileWidth = if (expand) GlanceModifier.fillMaxSize() else GlanceModifier.defaultWeight()
        var addedFirst = false
        for (section in sections) {
            val rendered = when (section) {
                WidgetSection.GYM_RING -> when {
                    gymRing != null -> {
                        if (addedFirst) Spacer(modifier = GlanceModifier.width(6.dp))
                        if (expand) {
                            SoloGymTile(gymRing, scale, modifier = tileWidth, appPackage = config.gymAppPackage)
                        } else {
                            GymRingIndicator(gymRing, scale)
                        }
                        true
                    }
                    state.gymLast7d != null && state.gymTarget != null -> {
                        if (addedFirst) Spacer(modifier = GlanceModifier.width(6.dp))
                        if (expand) {
                            SoloGymFallbackTile(state.gymLast7d!!, state.gymTarget!!, scale, modifier = tileWidth,
                                appPackage = config.gymAppPackage)
                        } else {
                            GymBar(state.gymLast7d!!, state.gymTarget!!, scale)
                        }
                        true
                    }
                    else -> false
                }
                WidgetSection.MONEY_TILE -> if (hasTileData(section, state, gymRing)) {
                    if (addedFirst) Spacer(modifier = GlanceModifier.width(6.dp))
                    val projectedDollars = state.discretionaryDollars ?: state.discretionaryCurrentDollars ?: 0
                    val stat = moneyStat(projectedDollars, state, config.moneyDisplayMode, config.ynabCategoryName,
                        compact = !expand)
                    val tap = externalAppClick(tileWidth, OpenExternalAppAction.TARGET_MONEY, config.moneyAppPackage)
                    if (expand) {
                        SoloMoneyTile(stat, scale, tap)
                    } else {
                        StatTile(stat.label, stat.value, moneySeverity, scale, tap, compact, namedWhenCompact = false)
                    }
                    true
                } else false
                WidgetSection.COURSEWORK_TILE -> if (state.courseworkHoursNext7d != null) {
                    if (addedFirst) Spacer(modifier = GlanceModifier.width(6.dp))
                    if (expand) {
                        SoloCourseworkTile(state.courseworkHoursNext7d!!, courseworkSeverity, scale, modifier = tileWidth)
                    } else {
                        StatTile("CLASS", formatHours(state.courseworkHoursNext7d!!), courseworkSeverity, scale,
                            tileWidth, compact)
                    }
                    true
                } else false
                WidgetSection.SLEEP_TILE -> if (state.sleepMinutes != null) {
                    if (addedFirst) Spacer(modifier = GlanceModifier.width(6.dp))
                    if (expand) {
                        SoloSleepTile(state.sleepMinutes!!, scale, modifier = tileWidth)
                    } else {
                        StatTile("SLEEP", formatSleepDuration(state.sleepMinutes!!), sleepSev, scale,
                            tileWidth, compact)
                    }
                    true
                } else false
                else -> false
            }
            if (rendered) addedFirst = true
        }
    }
}

internal fun externalAppClick(modifier: GlanceModifier, target: String, packageName: String): GlanceModifier {
    if (WidgetDisplayConfig.isPanelTarget(packageName)) {
        return modifier.clickable(actionRunCallback<OpenPanelAction>())
    }
    return if (packageName.isBlank()) {
        modifier.clickable(actionRunCallback<OpenExternalAppAction>(
            actionParametersOf(OpenExternalAppAction.TARGET_KEY to target),
        ))
    } else {
        modifier.clickable(actionRunCallback<OpenExternalAppAction>(
            actionParametersOf(
                OpenExternalAppAction.TARGET_KEY to target,
                OpenExternalAppAction.PACKAGE_KEY to packageName,
            ),
        ))
    }
}
