package com.lifeops.briefing

import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.scheduling.pickUpcoming
import com.lifeops.briefing.scheduling.rankedTasks
import com.lifeops.briefing.scheduling.stillOn
import com.lifeops.briefing.scheduling.upcomingEvents
import java.time.LocalDate
import java.time.ZoneId
import java.time.Instant
import com.lifeops.briefing.news.openStory
import com.lifeops.briefing.news.HeadlineStore
import com.lifeops.briefing.daily.headlines
import com.lifeops.briefing.daily.NewsItem
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.LocalContext
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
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

/** Between two cells. */
internal val COMBO_GAP = 4.dp

/** The screen's edge round the cells. A one-row strip has less height to give, so it keeps less. */
internal fun comboInset(placedHeight: Dp): Dp =
    if (placedHeight < 90.dp) 4.dp else (WIDGET_OUTER_RADIUS_DP - WIDGET_INNER_RADIUS_DP).dp

/** The "LifeOps Combo" and strip presets (see [WidgetDisplayConfig.comboGrid]):
 * one widget that picks how many cells to show from the placed size, since
 * separate widgets would leave launcher gaps between them. Charcoal panels on the
 * screen colour, as the full widget. Cells keep [SoloStatCard]'s typography;
 * a tight size shows fewer cells, not smaller text. */
@Composable
internal fun ComboGridContent(
    state: BriefingState, nextTasks: NextTasksState, config: WidgetDisplayConfig, phoneWeather: WeatherInfo? = null,
) {
    val weather = widgetWeather(phoneWeather, nextTasks, state)
    val placedSize = LocalSize.current
    val scale = effectiveWidgetScale(placedSize, config, solo = false, comboGrid = true)
    val headline = if (config.showsHeadline) rememberTopHeadline() else null
    val upcomingOn = WidgetSection.NOTABLE_EVENTS in config.sectionOrder &&
        WidgetSection.NOTABLE_EVENTS !in config.hiddenSections
    val now = System.currentTimeMillis()
    val zone = ZoneId.systemDefault()
    val events = if (!upcomingOn) emptyList() else upcomingEvents(
        stillOn(nextTasks.events, nextTasks.upcoming, Instant.ofEpochMilli(now), zone), state.notableEvents,
        LocalDate.now(zone))
    val tasks = if (upcomingOn) rankedTasks(nextTasks.tasks, now) else emptyList()
    val badges = LocalDueBadges.current
    val cells = comboCells(state, nextTasks, config, comboLayoutFor(placedSize), LocalRuleLabels.current,
        LocalSocialCadence.current, weather.temperatureF, headline, badges)
    val board = comboBoard(cells, placedSize, config.stripLayout, state.nudges.isNotEmpty()) ?: return
    val content = ComboContent(state, weather, scale, systemFontScale(), tasks, events, now)
    val card = GlanceModifier
        .fillMaxSize()
        .cornerRadius(WIDGET_OUTER_RADIUS_DP.dp)
        .background(Sign.Screen)
        .padding(comboInset(placedSize.height))
    val inset = comboInset(placedSize.height)
    val inside = DpSize(placedSize.width - inset * 2, placedSize.height - inset * 2)
    if (board.eventRow) {
        val rowSize = DpSize(inside.width, inside.height - STRIP_EVENTS_ROW_HEIGHT - COMBO_GAP)
        Column(modifier = card) {
            if (board.row.isNotEmpty()) {
                Row(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
                    ComboNodesAcross(board.row, content, rowSize)
                }
                ComboGapDown()
            }
            NextEventRow(tasks, events, state.nudges.firstOrNull(), scale, inside.width,
                if (board.row.isEmpty()) inside.height else STRIP_EVENTS_ROW_HEIGHT, now,
                if (board.row.isEmpty()) GlanceModifier.fillMaxSize()
                else GlanceModifier.fillMaxWidth().height(STRIP_EVENTS_ROW_HEIGHT))
        }
    } else {
        Row(modifier = card, verticalAlignment = Alignment.CenterVertically) {
            // A one-row strip has no upcoming cell; the due counts take a sliver at its end.
            val counts = config.stripLayout && upcomingOn && !badges.none
            ComboNodesAcross(board.row, content,
                if (counts) DpSize(inside.width - STRIP_COUNTS_WIDTH, inside.height) else inside)
            if (counts) {
                ComboGapAcross()
                DueBadgesPill(stacked = true)
            }
        }
    }
}

/** What every cell draws from. */
private data class ComboContent(
    val state: BriefingState, val weather: WeatherInfo, val scale: Float, val fontScale: Float,
    val tasks: List<NextTask>, val events: List<NotableEvent>, val now: Long,
)

// Each takes the room the whole group has, and hands every cell its equal share of it.
@Composable
private fun RowScope.ComboNodesAcross(nodes: List<ComboNode>, content: ComboContent, size: DpSize) {
    val each = DpSize((size.width - COMBO_GAP * (nodes.size - 1).coerceAtLeast(0)) / nodes.size.coerceAtLeast(1), size.height)
    nodes.forEachIndexed { index, node ->
        if (index > 0) ComboGapAcross()
        ComboNodeView(node, content, each, GlanceModifier.fillMaxSize().defaultWeight())
    }
}

@Composable
private fun ColumnScope.ComboNodesDown(nodes: List<ComboNode>, content: ComboContent, size: DpSize) {
    val each = DpSize(size.width, (size.height - COMBO_GAP * (nodes.size - 1).coerceAtLeast(0)) / nodes.size.coerceAtLeast(1))
    nodes.forEachIndexed { index, node ->
        if (index > 0) ComboGapDown()
        ComboNodeView(node, content, each, GlanceModifier.fillMaxWidth().defaultWeight())
    }
}

@Composable
private fun ComboNodeView(node: ComboNode, content: ComboContent, size: DpSize, modifier: GlanceModifier) {
    when (node) {
        is ComboNode.Cell -> ComboRenderCell(node.cell, content.state, content.weather.temperatureF,
            content.weather.highF, content.weather.lowF, content.weather.condition, content.scale,
            content.fontScale, size, content.tasks, content.events, content.now, modifier)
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
    tasks: List<NextTask>, events: List<NotableEvent>, nudges: List<String>, scale: Float, size: DpSize,
    fontScale: Float, now: Long, modifier: GlanceModifier = GlanceModifier,
) {
    // Only whole rows are drawn; the launcher would cut a partial one through the middle.
    // The + makes the heading row a finger tall.
    val height = size.height.value.toInt()
    val header = maxOf(addButtonDp(scale), lineDp(scaledSp(COMBO_EVENTS_HEADER_SP, scale), fontScale))
    val line = lineDp(scaledSp(COMBO_TILE_VALUE_SP, scale), fontScale)
    val counted = !LocalDueBadges.current.none
    // A narrow cell has no room for the counts beside the heading and the +.
    val wide = size.width.value >= COUNTS_BESIDE_HEADING_DP
    val need = (if (tasks.isEmpty()) 0 else 1) + (if (events.isEmpty()) 0 else 1)
    val cap = if (tasks.isEmpty()) COMBO_EVENTS_SHOWN else COMBO_EVENTS_SHOWN + 1
    val headed = ((height - 16 - header - if (counted && !wide) BADGE_HEIGHT_DP else 0) / (4 + line))
        .coerceIn(0, cap + 1)
    // Too short for a heading and what must be under it: the names are worth more than the heading.
    val headless = headed < need || headed == 0 && (nudges.isNotEmpty() || counted)
    val under = headless && counted && height - HEADLESS_PAD_DP - BADGE_HEIGHT_DP >= maxOf(need, 1) * line
    val room = if (!headless) headed else
        ((height - HEADLESS_PAD_DP - if (under) BADGE_HEIGHT_DP else 0) / line).coerceIn(1, cap)
    val total = tasks.size + events.size
    // The last row says how many are left out, when there is a row to spare for it.
    val shown = when {
        total <= minOf(room, cap) -> total
        room > maxOf(need, 1) -> minOf(room - 1, cap)
        else -> minOf(room, cap)
    }
    val rows = pickUpcoming(tasks, events, shown, now)
    val hidden = if (!headless && room > shown) total - shown else 0
    val spare = minOf(room, cap) - shown - if (hidden > 0) 1 else 0
    Column(
        // Start-aligned, not centered -- a list of lines reads as a list
        // when their left edges line up (how every other list in this app,
        // and every real agenda widget, does it); centering multi-line text
        // is the one thing that made this look like an odd one out
        // (confirmed 2026-07-15).
        modifier = modifier
            .cornerRadius(WIDGET_INNER_RADIUS_DP.dp)
            .background(ColorProvider(MONEY_SOLO_BG))
            .padding(horizontal = 8.dp, vertical = if (headless) (HEADLESS_PAD_DP / 2).dp else 8.dp),
        horizontalAlignment = Alignment.Start,
        verticalAlignment = Alignment.Top,
    ) {
        if (headless) {
            if (under) DueBadgesPill()
            Row(modifier = GlanceModifier.fillMaxWidth()) {
                Column(modifier = GlanceModifier.defaultWeight()) {
                    val width = size.width.value - 16 - if (counted && !under) STRIP_COUNTS_WIDTH.value else 0f
                    rows.forEach { UpcomingLine(it, scale, COMBO_TILE_VALUE_SP, width) }
                    if (rows.isEmpty()) nudges.firstOrNull()?.let { NudgeLine(it, scale) }
                }
                if (!under) DueBadgesPill(stacked = true)
            }
            return@Column
        }
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (total == 0 && nudges.isNotEmpty()) "Nudges" else "Coming up",
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight(),
                style = TextStyle(fontWeight = FontWeight.Bold, fontSize = maxOf(COMBO_EVENTS_HEADER_SP * scale, WIDGET_MIN_TEXT_SP).sp,
                    color = Sign.PanelInk),
            )
            if (wide) DueBadgesPill()
            AddButton(Sign.PanelInk, scale)
        }
        if (!wide) DueBadgesPill()
        // Always renders the card (background/padding above), even when
        // empty -- a genuinely empty upcoming-events list is a normal,
        // common result (most weeks have zero one-off events), not a
        // loading/error state, so this quadrant should say so rather than
        // leave a blank hole in an otherwise-solid combo card (confirmed
        // 2026-07-15: "what if we don't have any events there? ... this
        // widget should be dynamic").
        if (total == 0 && nudges.isNotEmpty()) {
            nudges.take(minOf(room, cap)).forEach { NudgeLine(it, scale) }
        } else if (total == 0) {
            if (room > 0) Text(
                text = "Nothing scheduled",
                maxLines = 1,
                modifier = GlanceModifier.padding(top = 4.dp),
                style = TextStyle(fontSize = (COMBO_TILE_VALUE_SP * scale).sp,
                    color = Sign.PanelMuted),
            )
        } else {
            rows.forEach {
                UpcomingLine(it, scale, COMBO_TILE_VALUE_SP, size.width.value - 16,
                    modifier = GlanceModifier.padding(top = 4.dp))
            }
            OverflowIndicator(hidden)
            // Tasks and events first: nudges only take the rows they leave free.
            nudges.take(spare.coerceAtLeast(0)).forEach { NudgeLine(it, scale) }
        }
    }
}

private const val COUNTS_BESIDE_HEADING_DP = 200

/** Above and below the lines of a cell with no heading: the smallest 2x2 still fits two. */
private const val HEADLESS_PAD_DP = 4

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
internal val STRIP_EVENTS_ROW_HEIGHT = WIDGET_TOUCH_DP.dp

/** A stacked pill of due counts and the gap before it. */
internal val STRIP_COUNTS_WIDTH = 34.dp

@Composable
internal fun NextEventRow(
    tasks: List<NextTask>, events: List<NotableEvent>, nudge: String?, scale: Float, width: Dp, height: Dp,
    now: Long, modifier: GlanceModifier,
) {
    Row(
        modifier = modifier
            .cornerRadius(WIDGET_INNER_RADIUS_DP.dp)
            .background(ColorProvider(MONEY_SOLO_BG))
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // As many lines as fit: the next task and the next event where there are two.
        val lines = (height.value / lineDp(scaledSp(COMBO_TILE_VALUE_SP, scale), systemFontScale())).toInt()
            .coerceIn(1, COMBO_EVENTS_SHOWN + 1)
        val rows = pickUpcoming(tasks, events, lines, now)
        Column(modifier = GlanceModifier.defaultWeight()) {
            if (rows.isNotEmpty()) {
                // The strip's padding, the counts and its add button take the rest.
                val counts = if (LocalDueBadges.current.none) 0f else STRIP_COUNTS_WIDTH.value
                rows.forEach { UpcomingLine(it, scale, COMBO_TILE_VALUE_SP, width.value - 16 - counts - addButtonDp(scale)) }
            } else if (nudge != null) {
                NudgeLine(nudge, scale)
            } else {
                Text(
                    text = "Nothing scheduled",
                    maxLines = 1,
                    style = TextStyle(fontSize = (COMBO_TILE_VALUE_SP * scale).sp, color = Sign.PanelMuted),
                )
            }
        }
        DueBadgesPill(stacked = lines >= 2)
        AddButton(Sign.PanelInk, scale)
    }
}

@Composable
internal fun ComboRenderCell(
    cell: ComboCell, state: BriefingState, temperatureF: Int?, highF: Int?, lowF: Int?, condition: String?,
    scale: Float, fontScale: Float, size: DpSize, tasks: List<NextTask>, events: List<NotableEvent>, now: Long,
    modifier: GlanceModifier,
) {
    val height = size.height.value
    // The full ring has a heading over it and maybe a word under it; without room it is the small ring.
    val gymWords = if (cell.gymRing != null || tileWord(LocalRuleLabels.current["gym"]) != null) 2 else 1
    val smallRing = cell.compact ||
        height < gymWords * lineDp(scaledSp(WIDGET_MIN_TEXT_SP, scale), fontScale) + 56 * scale + 12
    val shortWeather = height < 2 * COMPACT_WEATHER_PADDING_DP +lineDp(COMPACT_WEATHER_TEMP_SP * scale, fontScale) +
        lineDp(COMPACT_WEATHER_HILO_SP * scale, fontScale)
    when (cell.section) {
        WidgetSection.GYM_RING -> when {
            cell.stat != null -> ComboStatTile(cell.stat, scale, size,
                externalAppClick(modifier, OpenExternalAppAction.TARGET_GYM, cell.appPackage))
            cell.gymRing != null -> GymProgressCard(cell.gymRing, scale, modifier, cornerRadiusDp = WIDGET_INNER_RADIUS_DP.dp,
                statusVerticalPaddingDp = 4.dp, appPackage = cell.appPackage, compact = smallRing)
            cell.gymCompleted != null && cell.gymTarget != null ->
                GymFallbackProgressCard(cell.gymCompleted, cell.gymTarget, scale, modifier,
                cornerRadiusDp = WIDGET_INNER_RADIUS_DP.dp, statusVerticalPaddingDp = 4.dp, appPackage = cell.appPackage,
                    compact = smallRing)
        }
        WidgetSection.WEATHER -> temperatureF?.let {
            WeatherCard(it, highF, lowF, condition, scale, modifier = modifier,
                appPackage = cell.appPackage, compact = cell.compact, oneLine = shortWeather)
        }
        WidgetSection.NEWS -> cell.headline?.let { ComboHeadlineTile(it, scale, height, fontScale, modifier) }
        WidgetSection.NOTABLE_EVENTS -> ComboEventsTile(tasks, events, state.nudges, scale, size, fontScale, now,
            modifier = modifier)
        else -> cell.stat?.let { stat ->
            val target = if (cell.section == WidgetSection.MONEY_TILE) OpenExternalAppAction.TARGET_MONEY else null
            ComboStatTile(stat, scale, size,
                if (target != null) externalAppClick(modifier, target, cell.appPackage) else modifier)
        }
    }
}

// No sizing overrides -- SoloStatCard's own defaults,
// literally identical typography to every solo widget's own tile, now that
// a combo stat tile gets a genuine ~1 or ~2-column-wide share of the left
// half instead of a forced 3rd-of-a-row (see ComboGridContent's docstring).
@Composable
internal fun ComboStatTile(stat: SoloStatPresentation, scale: Float, size: DpSize, modifier: GlanceModifier) {
    SoloStatCard(
        label = stat.label,
        value = stat.value,
        status = stat.status,
        accent = stat.accent,
        scale = scale,
        modifier = modifier,
        secondary = stat.secondary,
        cornerRadiusDp = WIDGET_INNER_RADIUS_DP.dp,
        heightDp = size.height.value,
        widthDp = size.width.value,
    )
}

@Composable
private fun ComboGapDown() {
    Spacer(GlanceModifier.height(COMBO_GAP))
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
    val titleSp = scaledSp(HEADLINE_SP, scale)
    val sourceSp = scaledSp(WIDGET_MIN_TEXT_SP, scale)
    val lines = ((heightDp - 8 - lineDp(sourceSp, fontScale)) / lineDp(titleSp, fontScale)).toInt().coerceIn(1, 3)
    Column(
        modifier = (if (open == null) modifier else modifier.clickable(actionStartActivity(open)))
            .cornerRadius(WIDGET_INNER_RADIUS_DP.dp)
            .background(ColorProvider(MONEY_SOLO_BG))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            item.title, maxLines = lines,
            style = TextStyle(color = Sign.PanelInk, fontSize = titleSp.sp, fontWeight = FontWeight.Bold),
        )
        Text(item.outlet, maxLines = 1, style = TextStyle(color = Sign.PanelMuted, fontSize = sourceSp.sp))
    }
}

@Composable
private fun ComboGapAcross() {
    Spacer(GlanceModifier.width(COMBO_GAP))
}
