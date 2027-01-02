package com.lifeops.briefing

import java.time.Instant
import com.lifeops.briefing.news.openStory
import com.lifeops.briefing.news.HeadlineStore
import com.lifeops.briefing.daily.headlines
import com.lifeops.briefing.daily.NewsItem
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceModifier
import androidx.glance.LocalSize
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.ColumnScope
import androidx.glance.layout.Row
import androidx.glance.layout.RowScope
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
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.NotableEvent
import com.lifeops.briefing.data.WeatherInfo
import com.lifeops.briefing.data.WidgetDisplayConfig
import com.lifeops.briefing.data.WidgetSection
import com.lifeops.briefing.ui.SoloStatPresentation

/** The "LifeOps Combo" and strip presets (see [WidgetDisplayConfig.comboGrid]):
 * one gapless card that picks how many cells to show from the placed size, since
 * separate widgets would leave launcher gaps between them. Only the outer edge is
 * rounded: inner tiles stay flat (cornerRadiusDp = 0.dp), or rounded corners
 * meeting would leave see-through holes. Cells keep [SoloStatCard]'s typography;
 * a tight size shows fewer cells, not smaller text. */
@Composable
internal fun ComboGridContent(
    state: BriefingState, nextTasks: NextTasksState, config: WidgetDisplayConfig, phoneWeather: WeatherInfo? = null,
) {
    val weather = widgetWeather(phoneWeather, nextTasks, state)
    val placedSize = LocalSize.current
    val scale = effectiveWidgetScale(placedSize, config, solo = false, comboGrid = true)
    val headline = if (WidgetSection.NEWS in config.hiddenSections) null else rememberTopHeadline()
    val cells = comboCells(state, nextTasks, config, comboLayoutFor(placedSize), LocalRuleLabels.current,
        LocalSocialCadence.current, weather.temperatureF, headline)
    val board = comboBoard(cells, placedSize, config.stripLayout, state.nudges.isNotEmpty()) ?: return
    val content = ComboContent(state, weather, scale, systemFontScale())
    val card = GlanceModifier
        .fillMaxSize()
        .cornerRadius(COMBO_OUTER_RADIUS)
        .background(ColorProvider(COMBO_BG))
    if (board.eventRow) {
        val rowSize = DpSize(placedSize.width, placedSize.height - STRIP_EVENTS_ROW_HEIGHT - 1.dp)
        Column(modifier = card) {
            if (board.row.isNotEmpty()) {
                Row(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
                    ComboNodesAcross(board.row, content, rowSize)
                }
                ComboTileDividerHorizontal()
            }
            NextEventRow(state.notableEvents, state.nudges.firstOrNull(), scale,
                if (board.row.isEmpty()) GlanceModifier.fillMaxSize()
                else GlanceModifier.fillMaxWidth().height(STRIP_EVENTS_ROW_HEIGHT))
        }
    } else {
        Row(modifier = card) {
            ComboNodesAcross(board.row, content, placedSize)
        }
    }
}

/** What every cell draws from. */
private data class ComboContent(
    val state: BriefingState, val weather: WeatherInfo, val scale: Float, val fontScale: Float,
)

// Each takes the room the whole group has, and hands every cell its equal share of it.
@Composable
private fun RowScope.ComboNodesAcross(nodes: List<ComboNode>, content: ComboContent, size: DpSize) {
    val each = DpSize((size.width - (nodes.size - 1).coerceAtLeast(0).dp) / nodes.size.coerceAtLeast(1), size.height)
    nodes.forEachIndexed { index, node ->
        if (index > 0) ComboTileDivider()
        ComboNodeView(node, content, each, GlanceModifier.fillMaxSize().defaultWeight())
    }
}

@Composable
private fun ColumnScope.ComboNodesDown(nodes: List<ComboNode>, content: ComboContent, size: DpSize) {
    val each = DpSize(size.width, (size.height - (nodes.size - 1).coerceAtLeast(0).dp) / nodes.size.coerceAtLeast(1))
    nodes.forEachIndexed { index, node ->
        if (index > 0) ComboTileDividerHorizontal()
        ComboNodeView(node, content, each, GlanceModifier.fillMaxWidth().defaultWeight())
    }
}

@Composable
private fun ComboNodeView(node: ComboNode, content: ComboContent, size: DpSize, modifier: GlanceModifier) {
    when (node) {
        is ComboNode.Cell -> ComboRenderCell(node.cell, content.state, content.weather.temperatureF,
            content.weather.highF, content.weather.lowF, content.weather.condition, content.scale,
            content.fontScale, size, modifier)
        is ComboNode.Row -> Row(modifier = modifier) { ComboNodesAcross(node.children, content, size) }
        is ComboNode.Column -> Column(modifier = modifier) { ComboNodesDown(node.children, content, size) }
    }
}

/** Agenda-style combo cell. A notable event is a list item (day/time/title),
 * not a single stat -- it can't take the label/value/status-bar
 * [SoloStatCard] shape the left half's three tiles now use (see
 * ComboGridContent), so this stays its own flat agenda-list card instead,
 * same as the standalone "LifeOps Events" preset's list path
 * ([NotableEventsSection]) rather than its solo/compact
 * [SoloNotableEventTile] card. Background is the same neutral [MONEY_SOLO_BG]
 * every stat tile in this grid now uses, NOT [MONEY_TILE_OK_BG] (a former
 * version of this tile used that "ok"-severity green as a whole-card tint) --
 * a notable event has no severity dimension at all (informational, not "at
 * risk"), and painting the entire quadrant in the same green this app uses
 * to mean "money/coursework is fine" reads as a false status signal, not a
 * neutral one, exactly the "color as accent, not a full-bleed surface"
 * mistake android/CLAUDE.md's money-widget section already warns against
 * (confirmed 2026-07-15: "why is the upcoming events green"). Leads with a
 * "Coming up" header -- SAME text/weight/color NotableEventsSection's own
 * list-view header uses, just resized for this smaller footprint -- rather
 * than the old header-less version, whose single centered "Nothing
 * upcoming" line had nothing to visually anchor it and read as adrift in a
 * mostly-empty quadrant with no indication of what it even was (confirmed
 * 2026-07-15 UI audit: this was the one piece of the combo grid with no
 * label at all, when every OTHER quadrant -- SPEND/FRIENDS/CLASS -- has
 * one). Every state (empty or populated) now stacks top-down under that
 * header instead of centering, matching NotableEventsSection's own
 * Column(verticalAlignment = Top) shape for the identical data. Each row is
 * [NotableEventLine] -- see its doc for why day/time are their own
 * fixed-width columns, not just leading text. */
@Composable
internal fun ComboEventsTile(
    events: List<NotableEvent>, nudges: List<String>, scale: Float, size: DpSize, fontScale: Float,
    modifier: GlanceModifier = GlanceModifier,
) {
    // Only whole rows are drawn; the launcher would cut a partial one through the middle.
    val header = maxOf((22 * scale).toInt(), lineDp(COMBO_EVENTS_HEADER_SP * scale, fontScale))
    val row = 4 + lineDp(COMBO_TILE_VALUE_SP * scale, fontScale)
    val room = ((size.height.value.toInt() - 16 - header) / row).coerceIn(0, COMBO_EVENTS_SHOWN + 1)
    // The last row says how many are left out, when there is a row to spare for it.
    val shown = when {
        events.size <= minOf(room, COMBO_EVENTS_SHOWN) -> events.size
        room >= 2 -> minOf(room - 1, COMBO_EVENTS_SHOWN)
        else -> room
    }
    val hidden = if (room > shown) events.size - shown else 0
    val spare = minOf(room, COMBO_EVENTS_SHOWN) - shown - if (hidden > 0) 1 else 0
    Column(
        // Flat, not rounded -- see ComboGridContent's docstring: this tile
        // is an internal cell of ONE outer rounded/opaque card, not its own
        // floating card, so it must butt seamlessly against its neighbors.
        // Start-aligned, not centered -- a list of lines reads as a list
        // when their left edges line up (how every other list in this app,
        // and every real agenda widget, does it); centering multi-line text
        // is the one thing that made this look like an odd one out
        // (confirmed 2026-07-15).
        modifier = modifier
            .background(ColorProvider(MONEY_SOLO_BG))
            .padding(8.dp),
        horizontalAlignment = Alignment.Start,
        verticalAlignment = Alignment.Top,
    ) {
        // Too short for a heading and a row under it: the next name is worth more than the heading.
        if (room == 0 && (events.isNotEmpty() || nudges.isNotEmpty())) {
            events.firstOrNull()?.let { NotableEventLine(it, scale, COMBO_TILE_VALUE_SP, size.width.value - 16) }
                ?: NudgeLine(nudges.first(), scale)
            return@Column
        }
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (events.isEmpty() && nudges.isNotEmpty()) "Nudges" else "Coming up",
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight(),
                style = TextStyle(fontWeight = FontWeight.Bold, fontSize = (COMBO_EVENTS_HEADER_SP * scale).sp,
                    color = Sign.PanelInk),
            )
            AddButton(Sign.PanelInk, scale, size = 22)
        }
        // Always renders the card (background/padding above), even when
        // empty -- a genuinely empty upcoming-events list is a normal,
        // common result (most weeks have zero one-off events), not a
        // loading/error state, so this quadrant should say so rather than
        // leave a blank hole in an otherwise-solid combo card (confirmed
        // 2026-07-15: "what if we don't have any events there? ... this
        // widget should be dynamic").
        if (events.isEmpty() && nudges.isNotEmpty()) {
            nudges.take(minOf(room, COMBO_EVENTS_SHOWN)).forEach { NudgeLine(it, scale) }
        } else if (events.isEmpty()) {
            if (room > 0) Text(
                text = "Nothing scheduled",
                maxLines = 1,
                modifier = GlanceModifier.padding(top = 4.dp),
                style = TextStyle(fontSize = (COMBO_TILE_VALUE_SP * scale).sp,
                    color = Sign.PanelMuted),
            )
        } else {
            events.take(shown).forEach { event ->
                NotableEventLine(event, scale, COMBO_TILE_VALUE_SP, size.width.value - 16,
                    modifier = GlanceModifier.padding(top = 4.dp))
            }
            OverflowIndicator(hidden)
            // Events first: nudges only take the rows they leave free.
            nudges.take(spare.coerceAtLeast(0)).forEach { NudgeLine(it, scale) }
        }
    }
}

@Composable
internal fun NudgeLine(text: String, scale: Float) {
    Text(
        text = text,
        maxLines = 1,
        modifier = GlanceModifier.padding(top = 4.dp),
        style = TextStyle(fontSize = (COMBO_TILE_VALUE_SP * scale).sp, color = Sign.PanelInk),
    )
}

// The second row is one line; the cells above (the gym ring) keep the rest.
internal val STRIP_EVENTS_ROW_HEIGHT = 40.dp

@Composable
internal fun NextEventRow(events: List<NotableEvent>, nudge: String?, scale: Float, modifier: GlanceModifier) {
    Row(
        modifier = modifier
            .background(ColorProvider(MONEY_SOLO_BG))
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val next = events.firstOrNull()
        if (next == null && nudge != null) {
            NudgeLine(nudge, scale)
        } else if (next == null) {
            Text(
                text = "Nothing scheduled",
                maxLines = 1,
                style = TextStyle(fontSize = (COMBO_TILE_VALUE_SP * scale).sp, color = Sign.PanelMuted),
            )
        } else {
            // The strip's padding and its add button take the rest.
            NotableEventLine(next, scale, COMBO_TILE_VALUE_SP, LocalSize.current.width.value - 16 - addButtonDp(scale))
        }
        Spacer(modifier = GlanceModifier.defaultWeight())
        AddButton(Sign.PanelInk, scale)
    }
}

@Composable
internal fun ComboRenderCell(
    cell: ComboCell, state: BriefingState, temperatureF: Int?, highF: Int?, lowF: Int?, condition: String?,
    scale: Float, fontScale: Float, size: DpSize, modifier: GlanceModifier,
) {
    val height = size.height.value
    // The full ring has a word over it; without room for both it is the small ring.
    val smallRing = cell.compact || height < lineDp(8f * scale, fontScale) + 56 * scale + 12
    val shortWeather = height < 20 + lineDp(COMPACT_WEATHER_TEMP_SP * scale, fontScale) +
        lineDp(COMPACT_WEATHER_HILO_SP * scale, fontScale)
    when (cell.section) {
        WidgetSection.GYM_RING -> when {
            cell.stat != null -> ComboStatTile(cell.stat, scale, height,
                externalAppClick(modifier, OpenExternalAppAction.TARGET_GYM, cell.appPackage))
            cell.gymRing != null -> GymProgressCard(cell.gymRing, scale, modifier, cornerRadiusDp = 0.dp,
                statusVerticalPaddingDp = 4.dp, appPackage = cell.appPackage, compact = smallRing)
            cell.gymCompleted != null && cell.gymTarget != null ->
                GymFallbackProgressCard(cell.gymCompleted, cell.gymTarget, scale, modifier,
                cornerRadiusDp = 0.dp, statusVerticalPaddingDp = 4.dp, appPackage = cell.appPackage,
                    compact = smallRing)
        }
        WidgetSection.WEATHER -> temperatureF?.let {
            WeatherCard(it, highF, lowF, condition, scale, modifier = modifier, cornerRadiusDp = 0.dp,
                appPackage = cell.appPackage, compact = cell.compact, oneLine = shortWeather)
        }
        WidgetSection.NEWS -> cell.headline?.let { ComboHeadlineTile(it, scale, height, fontScale, modifier) }
        WidgetSection.NOTABLE_EVENTS -> ComboEventsTile(state.notableEvents, state.nudges, scale, size,
            fontScale, modifier = modifier)
        else -> cell.stat?.let { stat ->
            val target = if (cell.section == WidgetSection.MONEY_TILE) OpenExternalAppAction.TARGET_MONEY else null
            ComboStatTile(stat, scale, height,
                if (target != null) externalAppClick(modifier, target, cell.appPackage) else modifier)
        }
    }
}

// No sizing overrides -- SoloStatCard's own defaults (8f/22f/9f/5.dp),
// literally identical typography to every solo widget's own tile, now that
// a combo stat tile gets a genuine ~1 or ~2-column-wide share of the left
// half instead of a forced 3rd-of-a-row (see ComboGridContent's docstring).
@Composable
internal fun ComboStatTile(stat: SoloStatPresentation, scale: Float, heightDp: Float, modifier: GlanceModifier) {
    SoloStatCard(
        label = stat.label,
        value = stat.value,
        status = stat.status,
        accent = stat.accent,
        scale = scale,
        modifier = modifier,
        secondary = stat.secondary,
        cornerRadiusDp = 0.dp,
        heightDp = heightDp,
    )
}

@Composable
private fun rememberTopHeadline(): NewsItem? {
    val context = LocalContext.current
    val version by HeadlineStore.version.collectAsState()
    return remember(version) {
        headlines(HeadlineStore.read(context), DailyBriefingStore.settings(context), Instant.now()).firstOrNull()
    }
}

/** The top story over its source, with as many title lines as the cell holds whole. */
@Composable
private fun ComboHeadlineTile(item: NewsItem, scale: Float, heightDp: Float, fontScale: Float, modifier: GlanceModifier) {
    val open = openStory(item.url)
    val lines = ((heightDp - 8 - lineDp(9f * scale, fontScale)) / lineDp(12f * scale, fontScale)).toInt().coerceIn(1, 3)
    Column(
        modifier = (if (open == null) modifier else modifier.clickable(actionStartActivity(open)))
            .background(ColorProvider(MONEY_SOLO_BG)).padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            item.title, maxLines = lines,
            style = TextStyle(color = ColorProvider(Color.White), fontSize = (12 * scale).sp, fontWeight = FontWeight.Bold),
        )
        Text(
            item.outlet, maxLines = 1,
            style = TextStyle(color = ColorProvider(Color(0xFFCFDAF2)), fontSize = (9 * scale).sp),
        )
    }
}

@Composable
internal fun ComboTileDividerHorizontal() {
    Spacer(
        modifier = GlanceModifier
            .fillMaxWidth()
            .height(1.dp)
            .background(ColorProvider(COMBO_DIVIDER_COLOR)),
    )
}

@Composable
internal fun ComboTileDivider() {
    Spacer(
        modifier = GlanceModifier
            .fillMaxHeight()
            .width(1.dp)
            .background(ColorProvider(COMBO_DIVIDER_COLOR)),
    )
}
