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

internal const val BASE_TILE_EMOJI_SP = 16f

internal const val BASE_TILE_VALUE_SP = 18f

/** Icon+monospace-number card -- glyph replaces the label, number is the
 * one thing that needs to read at a glance, matching the gym ring's
 * icon-first visual language instead of a plain "$340" text run. Rounded
 * corners match MoneyTile's shape so the two read as one family of tile.
 * Emoji and value sit side by side (not stacked) so the tile reads as one
 * line, matching MoneyTile's single-line height in the shared TileRow.
 *
 * [severity], when non-null, tints the background the same
 * risk/watch/ok-green [MONEY_TILE_RISK_BG]/[MONEY_TILE_WATCH_BG]/
 * [MONEY_TILE_OK_BG] language [MoneyTile] already uses in this same shared
 * row -- until 2026-07-15 Coursework/Sleep rendered here as a permanently
 * neutral gray tile regardless of severity (Coursework's own severity was
 * even computed by [TileRow] and then silently discarded, never reaching
 * this composable at all), so Money was the only tile in the row whose
 * color ever told you anything, which is exactly the "coursework/social's
 * plain emoji+number StatTiles" inconsistency [SeverityValueTile]'s own
 * docstring already called out for the combo grid -- it just never got
 * fixed here, in the main widget's actual default shared row (confirmed
 * 2026-07-15: "why doesn't each individual section have the same UX
 * conventions"). Null (the default) keeps the plain neutral look for
 * anything with no severity signal to show, same "no data, no false signal"
 * reasoning [SocialTile] already uses for its own transparent/neutral
 * fallback. */
@Composable
internal fun StatTile(
    emoji: String, value: String, scale: Float, modifier: GlanceModifier = GlanceModifier,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    emojiSp: Float = BASE_TILE_EMOJI_SP, valueSp: Float = BASE_TILE_VALUE_SP, tilePadding: Dp = 6.dp,
    severity: String? = null,
) {
    val bg = when (severity) {
        null -> ColorProvider(MONEY_SOLO_BG)
        "risk", "fucked" -> ColorProvider(MONEY_TILE_RISK_BG)
        "watch" -> ColorProvider(MONEY_TILE_WATCH_BG)
        else -> ColorProvider(MONEY_TILE_OK_BG)
    }
    Row(
        modifier = modifier
            .cornerRadius(10.dp)
            .background(bg)
            .padding(tilePadding),
        horizontalAlignment = horizontalAlignment,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = emoji, style = TextStyle(fontSize = (emojiSp * scale).sp))
        Spacer(modifier = GlanceModifier.width(4.dp))
        Text(
            text = value,
            style = TextStyle(fontWeight = FontWeight.Bold, fontSize = (valueSp * scale).sp,
                color = ColorProvider(Sign.tileInk(severity))),
        )
    }
}

internal const val BASE_MONEY_FONT_SP = 22f

// Used only for the standalone "LifeOps Money" solo preset -- its widget-
// info XML declares the literal 40dp sizing-formula floor for n=1 (the one
// value mathematically guaranteed to render as a true 1x1, since bigger
// values kept rounding up to 2x2 on live-device testing; see
// money_widget_info.xml), which doesn't leave room for the 22sp default
// font without clipping (confirmed 2026-07-14).
internal const val MONEY_SOLO_FONT_SP = 13f

/** No glyph, no label -- just a value, big and bold, on a background tinted
 * by [severity] (green/amber/red translucent overlay) -- the shape
 * MoneyTile originated as (the amount itself IS the message for a money
 * figure) and now shared by every tile in [ComboGridContent] so
 * money/coursework/social read as one consistent family of card in that
 * merged 2x2 layout, rather than money's colored card sitting next to
 * coursework/social's plain emoji+number StatTiles (confirmed 2026-07-15:
 * user wants all three to visually match money's severity-colored style,
 * not the neutral StatTile look). */
@Composable
internal fun SeverityValueTile(
    value: String, severity: String?, scale: Float, modifier: GlanceModifier = GlanceModifier,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    verticalAlignment: Alignment.Vertical = Alignment.Top,
    fontSp: Float = BASE_MONEY_FONT_SP,
    tilePadding: Dp = 6.dp,
    // 0.dp from ComboGridContent -- see its docstring for why an internal
    // cell boundary must NOT be independently rounded (rounded corners
    // meeting rounded corners at a shared edge leaves a small gap there,
    // exposing whatever's behind the widget -- confirmed 2026-07-15: "there
    // aren't fuckass transparency parts, right?"). Every OTHER caller (the
    // shared TileRow on the full widget, where tiles have a real Spacer gap
    // between them) keeps the normal rounded-card look.
    cornerRadiusDp: Dp = 10.dp,
) {
    val bg = when (severity) {
        "risk", "fucked" -> MONEY_TILE_RISK_BG
        "watch" -> MONEY_TILE_WATCH_BG
        else -> MONEY_TILE_OK_BG
    }
    Column(
        modifier = modifier
            .cornerRadius(cornerRadiusDp)
            .background(ColorProvider(bg))
            .padding(tilePadding),
        horizontalAlignment = horizontalAlignment,
        verticalAlignment = verticalAlignment,
    ) {
        Text(
            text = value,
            style = TextStyle(fontWeight = FontWeight.Bold, fontSize = (fontSp * scale).sp,
                color = ColorProvider(Sign.tileInk(severity))),
        )
    }
}

/** Background color carries the same money severity attention.compute()
 * already decided -- green when fine, transparent yellow when the buffer's
 * thin, red when discretionary has gone negative -- looked up from
 * state.reasons rather than re-deriving the <0/<100 thresholds here, so the
 * widget can never disagree with the engine that owns severity. */
@Composable
internal fun MoneyTile(
    stat: SoloStatPresentation, severity: String?, scale: Float, modifier: GlanceModifier = GlanceModifier,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    verticalAlignment: Alignment.Vertical = Alignment.Top,
    fontSp: Float = BASE_MONEY_FONT_SP,
    tilePadding: Dp = 6.dp,
    soloStyle: Boolean = false,
    cornerRadiusDp: Dp = 10.dp,
    appPackage: String = "",
) {
    val clickableModifier = externalAppClick(modifier, OpenExternalAppAction.TARGET_MONEY, appPackage)
    if (soloStyle) {
        SoloMoneyTile(stat, scale, clickableModifier)
        return
    }
    SeverityValueTile(stat.value, severity, scale, clickableModifier,
        horizontalAlignment, verticalAlignment, fontSp, tilePadding, cornerRadiusDp)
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
    // 0.dp from ComboGridContent -- see SeverityValueTile's cornerRadiusDp
    // doc for why an internal cell boundary must stay flat, not rounded.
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
) {
    val fontScale = systemFontScale()
    fun line(sp: Float) = lineDp(sp * scale, fontScale)
    val under = if (secondary == null) 0 else line(8f)
    val tight = heightDp != null && heightDp <
        line(labelSp) + 3 + line(valueSp) + under + line(statusSp) + statusVerticalPaddingDp.value * 2
    // Short of room, a second figure needs a smaller first one, and the status keeps its
    // colour but gives up its word to the label and the figures.
    val shownValueSp = if (tight && secondary != null) 14f else valueSp
    val room = heightDp ?: Float.MAX_VALUE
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
                    fontSize = (labelSp * scale).sp,
                    color = Sign.PanelMuted,
                    textAlign = TextAlign.Center,
                ),
                modifier = GlanceModifier.fillMaxWidth(),
            )
            Text(
                text = value,
                maxLines = valueLines,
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
                        fontSize = (8f * scale).sp,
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
                .background(ColorProvider(accent))
                .padding(vertical = if (tight) 2.dp else statusVerticalPaddingDp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = status,
                maxLines = 1,
                style = TextStyle(
                    fontWeight = FontWeight.Bold,
                    fontSize = (statusSp * scale).sp,
                    color = ColorProvider(Color(0xFF171A20)),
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
 * MoneyTile already reads for its own severity, so this can't disagree with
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
 * StatTile children are a fixed ~100dp wide (STAT_TILE_WIDTH_DP), sized for
 * sharing a row with 2-3 other tiles on the full combo widget; as the SOLE
 * content of an entire standalone widget, that fixed width left most of
 * the widget's real footprint as dead empty space (confirmed 2026-07-13,
 * live device: "it should take up the whole space of a 2x1 widget"). Only
 * applied when [solo] is true (badge hidden AND this is the only visible
 * section) -- a tile sharing space with siblings must keep its compact
 * fixed width. */
@Composable
internal fun SoloableTileRow(
    section: WidgetSection, state: BriefingState, gymRing: GymRing?, scale: Float, solo: Boolean,
    config: WidgetDisplayConfig,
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
        TileRow(listOf(section), state, gymRing, scale, config = config)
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
 * [expand] stretches each StatTile-based child to fill the row's width
 * instead of its normal fixed STAT_TILE_WIDTH_DP -- only set true via
 * [SoloableTileRow] when this row is the widget's sole content; multiple
 * tiles sharing a row must keep their compact fixed width regardless. */
@Composable
internal fun TileRow(
    sections: List<WidgetSection>, state: BriefingState, gymRing: GymRing?, scale: Float, expand: Boolean = false,
    config: WidgetDisplayConfig,
) {
    val moneySeverity = tileSeverity(WidgetSection.MONEY_TILE, state)
    val courseworkSeverity = tileSeverity(WidgetSection.COURSEWORK_TILE, state)
    val sleepSev = tileSeverity(WidgetSection.SLEEP_TILE, state)
    if (sections.none { hasTileData(it, state, gymRing) }) return
    // fillMaxSize(), not just fillMaxWidth() -- a MoneyTile/StatTile asked
    // to fillMaxHeight() has nothing to fill if ITS parent Row only ever
    // claimed fillMaxWidth(): the Row would just wrap to its own content
    // height regardless, same "background box doesn't actually fill"
    // pattern already hit and fixed for CompactWeatherTile and the gym
    // ring (confirmed 2026-07-14: "the discretionary budget thing should
    // be 1x1" surfaced this same gap for MONEY_TILE/COURSEWORK_TILE/
    // SLEEP_TILE, which none of the earlier fixes touched).
    val rowModifier = if (expand) GlanceModifier.fillMaxSize() else GlanceModifier.fillMaxWidth()
    val tileWidth = if (expand) GlanceModifier.fillMaxSize() else GlanceModifier.width((STAT_TILE_WIDTH_DP * scale).dp)
    val tileAlignment = if (expand) Alignment.CenterHorizontally else Alignment.Start
    val tileVerticalAlignment = if (expand) Alignment.CenterVertically else Alignment.Top

    Row(
        // A tile that IS the whole widget gets no top gap: the launcher rounds
        // the widget's bounds, so a panel starting lower has flat top corners.
        modifier = rowModifier.padding(top = if (expand) 0.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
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
                    MoneyTile(
                        moneyStat(projectedDollars, state, config.moneyDisplayMode, config.ynabCategoryName,
                            compact = !expand),
                        moneySeverity, scale, modifier = tileWidth,
                        horizontalAlignment = tileAlignment, verticalAlignment = tileVerticalAlignment,
                        fontSp = if (expand) MONEY_SOLO_FONT_SP else BASE_MONEY_FONT_SP,
                        tilePadding = if (expand) 4.dp else 6.dp,
                        soloStyle = expand, appPackage = config.moneyAppPackage)
                    true
                } else false
                WidgetSection.COURSEWORK_TILE -> if (state.courseworkHoursNext7d != null) {
                    if (addedFirst) Spacer(modifier = GlanceModifier.width(6.dp))
                    if (expand) {
                        SoloCourseworkTile(state.courseworkHoursNext7d!!, courseworkSeverity, scale, modifier = tileWidth)
                    } else {
                        StatTile("📚", "${state.courseworkHoursNext7d}h", scale,
                            modifier = tileWidth, horizontalAlignment = tileAlignment, severity = courseworkSeverity)
                    }
                    true
                } else false
                WidgetSection.SLEEP_TILE -> if (state.sleepMinutes != null) {
                    if (addedFirst) Spacer(modifier = GlanceModifier.width(6.dp))
                    if (expand) {
                        SoloSleepTile(state.sleepMinutes!!, scale, modifier = tileWidth)
                    } else {
                        StatTile("😴", formatSleepDuration(state.sleepMinutes!!), scale,
                            modifier = tileWidth, horizontalAlignment = tileAlignment, severity = sleepSev)
                    }
                    true
                } else false
                else -> false
            }
            if (rendered) addedFirst = true
        }
    }
}

internal const val STAT_TILE_WIDTH_DP = 100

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
