package com.lifeops.briefing

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lifeops.briefing.data.AttentionReason
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.TodayEvent
import com.lifeops.briefing.data.WeatherInfo
import com.lifeops.briefing.data.WidgetDisplayConfig
import com.lifeops.briefing.data.WidgetSection
import com.lifeops.briefing.data.YnabCategoryBalance
import com.lifeops.briefing.ui.Signboard
import com.lifeops.briefing.ui.SoloStatPresentation
import com.lifeops.briefing.ui.severityDotColor
import com.lifeops.briefing.ui.gymFallbackStatPresentation
import com.lifeops.briefing.ui.MONEY_SOLO_OK_ACCENT

// The setup screen's plain-Compose drawing of the widget. What it shows and
// where comes from WidgetLayout.kt, WidgetComboLayout.kt and WidgetStats.kt.

/** Sample values shown when no real BriefingState has synced yet (e.g. a
 * widget placed before the first daily briefing has ever landed) -- so the
 * preview still means something on first configure, not just a blank box.
 * Deliberately NOT wired into the real BriefingWidget/BriefingContent
 * rendering path -- this is a plain-Compose approximation of that layout,
 * not a literal re-render of it (Glance composables run in a special
 * AppWidget composition that outputs RemoteViews, not something this
 * regular Activity's Compose tree can embed directly). Good enough to
 * show section order/visibility/grouping/scale at a glance; not intended
 * to be pixel-identical to the real widget. */
internal val SAMPLE_STATE = BriefingState(
    date = null, text = "Sample briefing text — this is what your paragraph will look like.",
    attentionState = "watch", attentionSymbol = "◆", attentionLabel = "WATCH",
    gymLast7d = 3, gymTarget = 4, discretionaryDollars = 210,
    discretionaryCurrentDollars = 250, discretionaryTodayDollars = 40,
    ynabCategoryBalances = listOf(YnabCategoryBalance("Fun", 250), YnabCategoryBalance("Eating Out", 75)),
    courseworkHoursNext7d = 4.5,
    temperatureF = 72, weatherHighF = 80, weatherLowF = 60, weatherCondition = "Sunny",
    sleepMinutes = 420, partnerDaysSince = 2, friendDaysSince = 5, friendDaysUntil = 4,
    reasons = listOf(AttentionReason("coursework", "risk"), AttentionReason("money", "watch")),
)
private val SAMPLE_TASKS = NextTasksState(
    tasks = listOf(
        NextTask(id = "sample-1", title = "Sample task", start = null),
        NextTask(id = "sample-2", title = "Another task", start = null),
    ),
    events = listOf(TodayEvent(title = "Sample event", start = null)),
)

private val PREVIEW_BG = Color(0xFF121417)
private val PREVIEW_ON_BG = Color.White
private val PREVIEW_ON_BG_DIM = Color(0xFFCFDAF2)
private val PREVIEW_TILE_BG = MONEY_SOLO_BG

@Composable
internal fun WidgetPreview(
    state: BriefingState?,
    nextTasks: NextTasksState?,
    config: WidgetDisplayConfig,
    cadence: SocialCadence,
    ruleLabels: Map<String, String>,
) {
    val usingSample = state?.fetchedAtEpochMillis == null
    val previewState = if (usingSample) SAMPLE_STATE else state
    val previewTasks = if (usingSample) SAMPLE_TASKS else (nextTasks ?: NextTasksState.empty())
    val scale = config.scale
    // The widget's own plan, without its size gating: a freshly placed widget
    // is small, and hiding what was just switched on would contradict the list.
    val plan = sectionPlan(config.sectionOrder, config.hiddenSections)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(PREVIEW_BG)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy((6 * scale).dp),
    ) {
        if (usingSample) {
            Text(
                text = "Sample data — nothing's synced to this widget yet",
                color = PREVIEW_ON_BG_DIM, fontSize = 10.sp,
            )
        }
        if (plan.showBadge && !previewState.attentionState.equals("ok", ignoreCase = true)) Row(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Signboard.Yellow)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${previewState.attentionSymbol ?: "●"} ${previewState.attentionLabel.orEmpty()}",
                color = Signboard.Charcoal, fontWeight = FontWeight.Black, fontSize = (17 * scale).sp,
            )
            if (plan.dotsInline && previewState.reasons.isNotEmpty()) {
                Spacer(modifier = Modifier.width((8 * scale).dp))
                PreviewSeverityDots(previewState.reasons, scale)
            }
            Spacer(modifier = Modifier.weight(1f))
            Text("+", color = Signboard.Charcoal, fontWeight = FontWeight.Black, fontSize = (22 * scale).sp)
        }

        for (group in plan.groups) {
            if (group.first() in TILE_SECTIONS) {
                val withData = group.filter { hasTileData(it, previewState, previewTasks.gymRing) }
                if (withData.isNotEmpty()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy((6 * scale).dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // The ring keeps its own width; the tiles share the rest.
                        withData.forEach {
                            PreviewTile(it, previewState, config,
                                if (it == WidgetSection.GYM_RING) Modifier else Modifier.weight(1f))
                        }
                    }
                }
                continue
            }
            when (group.first()) {
                WidgetSection.SEVERITY_DOTS -> if (previewState.reasons.isNotEmpty()) {
                    PreviewSeverityDots(previewState.reasons, scale)
                }
                WidgetSection.GYM_RING, WidgetSection.MONEY_TILE, WidgetSection.COURSEWORK_TILE,
                WidgetSection.SLEEP_TILE -> Unit // drawn above
                WidgetSection.WEATHER -> PreviewWeatherCard(widgetWeather(null, previewTasks, previewState), scale)
                WidgetSection.SOCIAL -> PreviewSocialRow(socialItems(previewState, ruleLabels, cadence), scale)
                WidgetSection.BRIEFING_PARAGRAPH ->
                    Text(
                        text = previewState.text ?: "",
                        color = PREVIEW_ON_BG, fontSize = (12 * scale).sp,
                        maxLines = 3,
                    )
                WidgetSection.TODAY_EVENTS -> previewTasks.events.forEach {
                    Text(text = "📅 ${it.title}", color = PREVIEW_ON_BG, fontSize = (11 * scale).sp)
                }
                WidgetSection.UP_NEXT -> if (previewTasks.tasks.isNotEmpty()) {
                    Column {
                        Text(text = "Up next", color = PREVIEW_ON_BG, fontWeight = FontWeight.Bold,
                            fontSize = (11 * scale).sp)
                        previewTasks.tasks.take(MIN_TASKS_SHOWN).forEach {
                            Text(text = "○ ${it.title}", color = PREVIEW_ON_BG, fontSize = (11 * scale).sp)
                        }
                    }
                }
                WidgetSection.NOTABLE_EVENTS -> {
                    Column {
                        Text(text = "Coming up", color = PREVIEW_ON_BG, fontWeight = FontWeight.Bold,
                            fontSize = (11 * scale).sp)
                        if (previewState.notableEvents.isEmpty()) {
                            Text(text = "Nothing scheduled", color = PREVIEW_ON_BG_DIM, fontSize = (11 * scale).sp)
                        } else {
                            previewState.notableEvents.take(COMBO_EVENTS_SHOWN).forEach {
                                Text(text = "📅 ${it.title}", color = PREVIEW_ON_BG, fontSize = (11 * scale).sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The preset's shape on the setup screen, which has no placed size to read. */
internal enum class ComboShape(
    /** The size the model lays the cells out for. */
    val placed: DpSize,
    val aspect: Float,
) {
    SQUARE(DpSize(180.dp, 180.dp), 1f),
    STRIP(DpSize(250.dp, 56.dp), 250f / 56f),
    STRIP_TALL(DpSize(250.dp, 150.dp), 250f / 110f),
}

/** The combo and strip presets, drawn from the widget's own [comboBoard]. */
@Composable
internal fun ComboGridPreview(
    state: BriefingState?,
    nextTasks: NextTasksState?,
    config: WidgetDisplayConfig,
    cadence: SocialCadence,
    ruleLabels: Map<String, String>,
    shape: ComboShape,
) {
    val usingSample = state?.fetchedAtEpochMillis == null
    val previewState = if (usingSample) SAMPLE_STATE else state
    val previewTasks = if (usingSample) SAMPLE_TASKS else (nextTasks ?: NextTasksState.empty())
    val scale = config.scale
    val weather = widgetWeather(null, previewTasks, previewState)
    val cells = comboCells(previewState, previewTasks, config, comboLayoutFor(shape.placed), ruleLabels, cadence,
        weather.temperatureF)
    val board = comboBoard(cells, shape.placed, config.stripLayout, previewState.nudges.isNotEmpty())
    val content = PreviewCombo(weather, ruleLabels, scale)
    Column(verticalArrangement = Arrangement.spacedBy((6 * scale).dp)) {
        if (usingSample) {
            Text(
                text = "Sample data — nothing's synced to this widget yet",
                color = PREVIEW_ON_BG_DIM, fontSize = 10.sp,
            )
        }
        val card = Modifier
            .fillMaxWidth()
            .aspectRatio(shape.aspect)
            .clip(RoundedCornerShape(COMBO_OUTER_RADIUS))
            .background(COMBO_BG)
        if (board?.eventRow == true) {
            Column(modifier = card) {
                if (board.row.isNotEmpty()) {
                    Row(modifier = Modifier.fillMaxWidth().weight(1f)) { PreviewNodesAcross(board.row, content) }
                    ComboPreviewDividerHorizontal()
                }
                Row(
                    modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = (8 * scale).dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val next = previewState.notableEvents.firstOrNull()
                    Text(
                        text = next?.let { "${it.weekday.take(3)} · ${it.title}" }
                            ?: previewState.nudges.firstOrNull() ?: "Nothing scheduled",
                        color = PREVIEW_ON_BG, fontWeight = FontWeight.Bold,
                        fontSize = (COMBO_TILE_VALUE_SP * scale).sp, maxLines = 1,
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    Text("+", color = PREVIEW_ON_BG, fontWeight = FontWeight.Black, fontSize = (22 * scale).sp)
                }
            }
        } else {
            Row(modifier = card) { PreviewNodesAcross(board?.row.orEmpty(), content) }
        }
        // Events take a cell only at sizes this preview does not draw, so say so.
        val eventsOn = WidgetSection.NOTABLE_EVENTS !in config.hiddenSections &&
            WidgetSection.NOTABLE_EVENTS in config.sectionOrder
        if (eventsOn && board?.eventRow != true) {
            val note = if (shape == ComboShape.SQUARE) "shown at larger placed sizes" else
                "shown when this replaces a stat tile"
            Text(
                text = if (previewState.notableEvents.isEmpty()) {
                    "Notable events: nothing scheduled"
                } else {
                    "Notable events ($note): " + previewState.notableEvents.take(2).joinToString(", ") { it.title }
                },
                color = PREVIEW_ON_BG_DIM, fontSize = (10 * scale).sp,
            )
        }
    }
}

/** What every preview cell draws from. */
private data class PreviewCombo(val weather: WeatherInfo, val ruleLabels: Map<String, String>, val scale: Float)

@Composable
private fun RowScope.PreviewNodesAcross(nodes: List<ComboNode>, content: PreviewCombo) {
    nodes.forEachIndexed { index, node ->
        if (index > 0) ComboPreviewDivider()
        PreviewNode(node, content, Modifier.fillMaxHeight().weight(1f))
    }
}

@Composable
private fun ColumnScope.PreviewNodesDown(nodes: List<ComboNode>, content: PreviewCombo) {
    nodes.forEachIndexed { index, node ->
        if (index > 0) ComboPreviewDividerHorizontal()
        PreviewNode(node, content, Modifier.fillMaxWidth().weight(1f))
    }
}

@Composable
private fun PreviewNode(node: ComboNode, content: PreviewCombo, modifier: Modifier) {
    when (node) {
        is ComboNode.Cell -> PreviewCell(node.cell, content, modifier)
        is ComboNode.Row -> Row(modifier = modifier) { PreviewNodesAcross(node.children, content) }
        is ComboNode.Column -> Column(modifier = modifier) { PreviewNodesDown(node.children, content) }
    }
}

@Composable
private fun PreviewCell(cell: ComboCell, content: PreviewCombo, modifier: Modifier) {
    val scale = content.scale
    if (cell.section == WidgetSection.WEATHER) {
        Row(
            modifier = modifier.background(Signboard.Blue).padding((4 * scale).dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = "${content.weather.temperatureF}°F", color = Color.White, fontWeight = FontWeight.Bold,
                fontSize = (COMBO_TILE_VALUE_SP * scale).sp)
            Text(text = weatherEmoji(content.weather.condition), fontSize = (COMBO_TILE_VALUE_SP * scale).sp)
        }
        return
    }
    // The widget draws the gym as a ring; here it is its figures.
    val stat = cell.stat
        ?: cell.gymRing?.let { gymStatPresentation(it, content.ruleLabels["gym"]) }
        ?: cell.gymCompleted?.let { done -> cell.gymTarget?.let { gymFallbackStatPresentation(done, it) } }
    if (stat != null) ComboPreviewStatTile(stat, scale, modifier) else Spacer(modifier = modifier)
}

// The sizes SoloStatCard draws with where it has room -- its own copy since Glance's
// TextStyle and Compose's are different types.
private const val COMBO_PREVIEW_LABEL_SP = 10f
private const val COMBO_PREVIEW_VALUE_SP = 22f
private const val COMBO_PREVIEW_STATUS_SP = 11f
private val COMBO_PREVIEW_STATUS_PADDING = 5.dp

/** Plain-Compose twin of [SoloStatCard]'s label/value/status-bar shape --
 * every solo widget (Money/Coursework/Sleep/Social/Events) uses that shape
 * via Glance, and the combo grid's stat tiles now match it EXACTLY (see
 * ComboGridContent's docstring on why the old combo-specific shrunk sizes
 * are gone) rather than the old flat value-only [ComboPreviewTile] it
 * replaces, or the smaller COMBO_LABEL_SP/COMBO_STATUS_SP-based sizing this
 * used before 2026-07-15. */
@Composable
private fun ComboPreviewStatTile(stat: SoloStatPresentation, scale: Float, modifier: Modifier) {
    Column(
        modifier = modifier.background(MONEY_SOLO_BG),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(text = stat.label, color = PREVIEW_ON_BG_DIM, fontWeight = FontWeight.Bold,
            fontSize = (COMBO_PREVIEW_LABEL_SP * scale).sp, maxLines = 1)
        Text(text = stat.value, color = PREVIEW_ON_BG, fontWeight = FontWeight.Bold,
            fontSize = (COMBO_PREVIEW_VALUE_SP * scale).sp, maxLines = 1,
            modifier = Modifier.padding(top = 1.dp))
        stat.secondary?.let {
            Text(text = it, color = PREVIEW_ON_BG_DIM, fontWeight = FontWeight.Bold,
                fontSize = (COMBO_PREVIEW_LABEL_SP * scale).sp, maxLines = 1,
                modifier = Modifier.padding(top = 1.dp))
        }
        Spacer(modifier = Modifier.height((4 * scale).dp))
        // As on the widget: a filled bar only when something needs attention.
        val alert = stat.accent != MONEY_SOLO_OK_ACCENT
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (alert) stat.accent else Color.Transparent)
                .padding(vertical = COMBO_PREVIEW_STATUS_PADDING),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = stat.status, color = if (alert) Color(0xFF171A20) else stat.accent,fontWeight = FontWeight.Bold,
                fontSize = (COMBO_PREVIEW_STATUS_SP * scale).sp, maxLines = 1)
        }
    }
}

// Plain-Compose twin of ComboTileDividerHorizontal.
@Composable
private fun ComboPreviewDividerHorizontal() {
    Spacer(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(COMBO_DIVIDER_COLOR),
    )
}

// Plain-Compose twin of ComboTileDivider -- see its doc for why this is an
// opaque hairline, not a transparent Spacer gap.
@Composable
private fun ComboPreviewDivider() {
    Spacer(
        modifier = Modifier
            .fillMaxHeight()
            .width(1.dp)
            .background(COMBO_DIVIDER_COLOR),
    )
}

@Composable
private fun PreviewTile(
    section: WidgetSection, state: BriefingState, config: WidgetDisplayConfig, modifier: Modifier,
) {
    val scale = config.scale
    val severity = tileSeverity(section, state)
    val (caption, value) = when (section) {
        // The widget's gym ring shows no count, so neither does this.
        WidgetSection.GYM_RING -> "🏋" to ""
        WidgetSection.MONEY_TILE -> moneyStat(
            state.discretionaryDollars ?: state.discretionaryCurrentDollars ?: 0,
            state, config.moneyDisplayMode, config.ynabCategoryName, compact = true,
        ).let { it.label to it.value }
        WidgetSection.COURSEWORK_TILE -> "📚 CLASS" to "${state.courseworkHoursNext7d ?: 0}h"
        WidgetSection.SLEEP_TILE -> "😴 SLEEP" to formatSleepDuration(state.sleepMinutes ?: 0)
        else -> "" to ""
    }
    val bg = when (severity) {
        null -> PREVIEW_TILE_BG
        "risk", "fucked" -> MONEY_TILE_RISK_BG
        "watch" -> MONEY_TILE_WATCH_BG
        else -> MONEY_TILE_OK_BG
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .padding((5 * scale).dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text = caption, color = Sign.tileInk(severity), fontWeight = FontWeight.Bold,
            fontSize = (TILE_CAPTION_SP * scale).sp, maxLines = 1)
        if (value.isNotEmpty()) {
            Text(text = value, color = Sign.tileInk(severity), fontWeight = FontWeight.Bold,
                fontSize = (BASE_TILE_VALUE_SP * scale).sp, maxLines = 1)
        }
    }
}

@Composable
private fun PreviewWeatherCard(weather: WeatherInfo, scale: Float) {
    val temperatureF = weather.temperatureF ?: return
    // Mirrors the real WeatherCard in BriefingWidget.kt (temp+unit+hi/lo
    // on the left, condition glyph+label on the right) -- the earlier
    // version of this preview dropped high/low entirely, which made the
    // card look like it wasn't earning its full-width space (confirmed
    // 2026-07-13).
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            // Matches the real WeatherCard's WEATHER_BG -- kept as its
            // own literal here since the preview is plain Compose (not
            // Glance), not something that can import a GlanceModifier-side
            // color, but it's the same #2F4D80 app-accent blue, not a
            // separately-drifting value.
            .background(Signboard.Blue)
            .padding((10 * scale).dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        // Two flat rows (temp+unit, then high/low side by side) -- matches
        // WeatherCard in BriefingWidget.kt exactly. A Row with a
        // multi-line Column nested beside the big number looked fine here
        // (plain Compose) but broke on the real Glance-rendered widget, so
        // this preview switched to the same two-simple-rows shape the real
        // widget now uses rather than keep previewing a layout the actual
        // widget doesn't render (confirmed 2026-07-13). lineHeight is set
        // explicitly to match fontSize on every line -- Text() only
        // overriding fontSize keeps the inherited (much taller) MaterialTheme
        // default line height, which caused an earlier vertical gap bug.
        Column {
            // Top-aligned: matches WeatherCard -- the closest available
            // approximation of a top-right superscript given neither
            // Compose nor the real widget's Glance TextStyle support
            // baselineShift (confirmed 2026-07-13, user's call).
            Row(verticalAlignment = Alignment.Top) {
                Text(text = "$temperatureF", color = Color.White, fontWeight = FontWeight.Bold,
                    fontSize = (28 * scale).sp)
                Text(text = "°F", color = Color.White, fontSize = (11 * scale).sp, lineHeight = (11 * scale).sp)
            }
            // Both on the same font size, matching WeatherCard's fix --
            // no reason for high/low to differ now that they're side by
            // side on one row instead of two differently-sized lines.
            Row {
                weather.highF?.let {
                    Text(text = "↑${it}°", color = Color.White,
                        fontSize = (10 * scale).sp, lineHeight = (10 * scale).sp)
                }
                if (weather.highF != null && weather.lowF != null) {
                    Spacer(modifier = Modifier.width((6 * scale).dp))
                }
                weather.lowF?.let {
                    Text(text = "↓${it}°", color = Color.White,
                        fontSize = (10 * scale).sp, lineHeight = (10 * scale).sp)
                }
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text = weatherEmoji(weather.condition), fontSize = (22 * scale).sp)
            weather.condition?.let { Text(text = it, color = Color.White, fontSize = (10 * scale).sp) }
        }
    }
}

@Composable
private fun PreviewSocialRow(items: List<SocialItem>, scale: Float) {
    Row(horizontalArrangement = Arrangement.spacedBy((6 * scale).dp)) {
        items.forEach { PreviewSocialChip(it.emoji, it.metric, scale) }
    }
}

/** Plain-Compose twin of [SocialTile]'s rounded, metric-tinted chip -- this
 * preview used to render Social as bare emoji+text with no card/color at
 * all, the widest gap between this screen and the real widget of any
 * section (Money/Coursework/Sleep at least got a flat neutral tile; Social
 * got nothing). Reuses [SocialMetric.bgColor] directly rather than
 * re-deriving planned/overdue thresholds a third time (BriefingWidget.kt's
 * own [SocialTile] and [socialSeverity] already read the same property),
 * so this can't disagree with the real widget about what color a given
 * metric gets (confirmed 2026-07-15 audit: "ensure they are consistent with
 * each other and the UX principles"). */
@Composable
private fun PreviewSocialChip(emoji: String, metric: SocialMetric, scale: Float) {
    val bg = if (metric.bgColor == Color(0x00000000)) PREVIEW_TILE_BG else metric.bgColor
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .padding((6 * scale).dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = emoji, fontSize = (17 * scale).sp)
        Spacer(modifier = Modifier.width((4 * scale).dp))
        Column {
            Text(text = "${metric.daysSince}d ago", color = Sign.tileInk(metric.severity),
                fontWeight = FontWeight.Bold, fontSize = (SOCIAL_VALUE_SP * scale).sp)
            metric.daysUntil?.let {
                Text(text = "${it}d next", color = Sign.tileInk(metric.severity),
                    fontSize = (SOCIAL_NEXT_SP * scale).sp)
            }
        }
    }
}

/** Reuses BriefingWidget's own domain order/ranking/color logic
 * (DOT_DOMAIN_ORDER, worstSeverityByDomain, severityDotColor -- made
 * internal specifically for this) rather than re-deriving "which domain is
 * worst" a second time, so the preview can never disagree with the real
 * widget about what a dot's color means. Only the rendering itself
 * (a plain Compose circle vs. Glance's bitmap-Image trick) differs. */
@Composable
private fun PreviewSeverityDots(reasons: List<AttentionReason>, scale: Float) {
    val worstByDomain = worstSeverityByDomain(reasons)
    Row(horizontalArrangement = Arrangement.spacedBy((5 * scale).dp), verticalAlignment = Alignment.CenterVertically) {
        DOT_DOMAIN_ORDER.forEach { domain ->
            val severity = worstByDomain[domain] ?: "ok"
            Box(
                modifier = Modifier
                    .size((7 * scale).dp)
                    .clip(RoundedCornerShape(50))
                    .background(severityDotColor(severity)),
            )
        }
    }
}
