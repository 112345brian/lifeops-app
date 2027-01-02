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

internal const val TILE_CAPTION_SP = 10f

internal const val BASE_TILE_VALUE_SP = 18f

/** One tile of the full widget's shared row: what it is over its figure, the same shape for
 * money, coursework and sleep so a row of them lines up. Filled by [severity], blue without one.
 * [compact] (no height for two lines) keeps the figure and its [icon]. */
@Composable
internal fun StatTile(
    icon: String, word: String, value: String, severity: String?, scale: Float,
    modifier: GlanceModifier = GlanceModifier, compact: Boolean = false,
) {
    val bg = when (severity) {
        "risk", "fucked" -> MONEY_TILE_RISK_BG
        "watch" -> MONEY_TILE_WATCH_BG
        else -> MONEY_SOLO_BG
    }
    val ink = ColorProvider(Sign.tileInk(severity))
    Column(
        modifier = modifier
            .cornerRadius(10.dp)
            .background(ColorProvider(bg))
            .padding(horizontal = 4.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (!compact) {
            Text(text = "$icon $word".trim(), maxLines = 1,
                style = TextStyle(fontWeight = FontWeight.Bold, fontSize = (TILE_CAPTION_SP * scale).sp, color = ink))
        }
        Text(
            text = if (compact) "$icon $value".trim() else value,
            maxLines = 1,
            style = TextStyle(fontWeight = FontWeight.Bold, fontSize = (BASE_TILE_VALUE_SP * scale).sp, color = ink),
        )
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
    labelSp: Float = 8f,
    valueSp: Float = 22f,
    statusSp: Float = 9f,
    // 0.dp from ComboGridContent -- rounded corners meeting at a shared
    // edge would leave a see-through gap, so a cell stays flat.
    cornerRadiusDp: Dp = 14.dp,
    // Tighter than the default 5.dp in ComboGridContent's combo tiles --
    // each one is only ~1/3 the width AND a fraction of the height of a
    // real solo widget, so the same absolute padding used a
    // disproportionate share of the available vertical room.
    statusVerticalPaddingDp: Dp = 5.dp,
    valueLines: Int = 1,
    /** The room there is, when it may be less than everything needs. The label, then the
     * second figure, are left out whole to keep the value and its status from being cut. */
    heightDp: Float? = null,
    widthDp: Float? = null,
) {
    val fontScale = systemFontScale()
    fun line(sp: Float) = lineDp(sp * scale, fontScale)
    // Without a cell of its own the card is the whole widget.
    val room = heightDp ?: LocalSize.current.height.value
    val wide = widthDp ?: LocalSize.current.width.value
    // Words two sizes up where all of it still fits; the small ones where it does not.
    val roomy = wide >= 80 && room >= line(labelSp + 2) + 3 + valueLines * line(valueSp) +
        (if (secondary == null) 0 else line(10f)) + line(statusSp + 2) + statusVerticalPaddingDp.value * 2
    val shownLabelSp = if (roomy) labelSp + 2 else labelSp
    val shownStatusSp = if (roomy) statusSp + 2 else statusSp
    val secondarySp = if (roomy) 10f else 8f
    val under = if (secondary == null) 0 else line(secondarySp)
    val tight = !roomy && room <
        line(labelSp) + 3 + line(valueSp) + under + line(statusSp) + statusVerticalPaddingDp.value * 2
    // Only what needs attention gets a filled bar; all is well is just a word.
    val alert = accent != MONEY_SOLO_OK_ACCENT
    // Short of room, a second figure needs a smaller first one, and the status keeps its
    // colour but gives up its word to the label and the figures.
    val shownValueSp = if (tight && secondary != null) 14f else valueSp
    val showWord = !tight || (secondary == null && room >= line(labelSp) + line(valueSp) + line(statusSp) + 4)
    val showLabel = !tight || room >= line(labelSp) + line(shownValueSp) + under + 2
    val showSecondary = !tight || room >= line(shownValueSp) + under + 2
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
            if (showLabel) Text(
                text = label,
                maxLines = 1,
                style = TextStyle(
                    fontWeight = FontWeight.Bold,
                    fontSize = (shownLabelSp * scale).sp,
                    color = Sign.PanelMuted,
                    textAlign = TextAlign.Center,
                ),
                modifier = GlanceModifier.fillMaxWidth(),
            )
            Text(
                text = value,
                maxLines = if (tight) 1 else valueLines,
                style = TextStyle(
                    fontWeight = FontWeight.Bold,
                    fontSize = (shownValueSp * scale).sp,
                    color = Sign.PanelInk,
                    textAlign = TextAlign.Center,
                ),
                modifier = GlanceModifier.fillMaxWidth().padding(top = if (tight) 0.dp else 2.dp),
            )
            secondary?.takeIf { showSecondary }?.let {
                Text(
                    text = it,
                    maxLines = 1,
                    style = TextStyle(
                        fontWeight = FontWeight.Bold,
                        fontSize = (secondarySp * scale).sp,
                        color = Sign.PanelMuted,
                        textAlign = TextAlign.Center,
                    ),
                    modifier = GlanceModifier.fillMaxWidth().padding(top = if (tight) 0.dp else 1.dp),
                )
            }
        }
        Spacer(modifier = GlanceModifier.defaultWeight())
        if (!showWord) {
            Spacer(modifier = GlanceModifier.fillMaxWidth().height(2.dp).background(ColorProvider(accent)))
        } else Box(
            modifier = GlanceModifier
                .fillMaxWidth()
                .then(if (alert) GlanceModifier.background(ColorProvider(accent)) else GlanceModifier)
                .padding(vertical = if (tight) 2.dp else statusVerticalPaddingDp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = status,
                maxLines = 1,
                style = TextStyle(
                    fontWeight = FontWeight.Bold,
                    fontSize = (shownStatusSp * scale).sp,
                    color = ColorProvider(if (alert) Color(0xFF171A20) else accent),
                    textAlign = TextAlign.Center,
                ),
                modifier = GlanceModifier.fillMaxWidth(),
            )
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
internal fun SoloCourseworkTile(
    hours: Double, severity: String?, scale: Float, modifier: GlanceModifier,
    labelSp: Float = 8f, valueSp: Float = 22f, statusSp: Float = 9f,
    cornerRadiusDp: Dp = 14.dp, statusVerticalPaddingDp: Dp = 5.dp,
) {
    val stat = courseworkStatPresentation(hours, severity)
    SoloStatCard(label = stat.label, value = stat.value, status = stat.status,
        accent = stat.accent, scale = scale, modifier = modifier,
        labelSp = labelSp, valueSp = valueSp, statusSp = statusSp,
        cornerRadiusDp = cornerRadiusDp, statusVerticalPaddingDp = statusVerticalPaddingDp)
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
    SoloStatCard(label = label, value = "\u2013", status = "NO DATA", accent = MONEY_SOLO_OK_ACCENT,
        scale = scale, modifier = GlanceModifier.fillMaxSize())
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
                        StatTile("", stat.label, stat.value, moneySeverity, scale, tap, compact)
                    }
                    true
                } else false
                WidgetSection.COURSEWORK_TILE -> if (state.courseworkHoursNext7d != null) {
                    if (addedFirst) Spacer(modifier = GlanceModifier.width(6.dp))
                    if (expand) {
                        SoloCourseworkTile(state.courseworkHoursNext7d!!, courseworkSeverity, scale, modifier = tileWidth)
                    } else {
                        StatTile("📚", "CLASS", "${state.courseworkHoursNext7d}h", courseworkSeverity, scale,
                            tileWidth, compact)
                    }
                    true
                } else false
                WidgetSection.SLEEP_TILE -> if (state.sleepMinutes != null) {
                    if (addedFirst) Spacer(modifier = GlanceModifier.width(6.dp))
                    if (expand) {
                        SoloSleepTile(state.sleepMinutes!!, scale, modifier = tileWidth)
                    } else {
                        StatTile("😴", "SLEEP", formatSleepDuration(state.sleepMinutes!!), sleepSev, scale,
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
