package com.lifeops.briefing

import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.Canvas
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import com.lifeops.briefing.scheduling.DueBadges
import com.lifeops.briefing.scheduling.UpcomingRow
import com.lifeops.briefing.scheduling.eventRank
import com.lifeops.briefing.scheduling.pickUpcoming
import com.lifeops.briefing.scheduling.rankedTasks
import com.lifeops.briefing.scheduling.topKeepingOrder
import com.lifeops.briefing.scheduling.upcomingEvents
import java.time.LocalDate
import com.lifeops.briefing.daily.NewsItem
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lifeops.briefing.data.AttentionReason
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.GymRing
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.TodayEvent
import com.lifeops.briefing.data.WeatherInfo
import com.lifeops.briefing.data.WidgetDisplayConfig
import com.lifeops.briefing.data.WidgetSection
import com.lifeops.briefing.data.YnabCategoryBalance
import com.lifeops.briefing.ui.MONEY_SOLO_OK_ACCENT
import com.lifeops.briefing.ui.Signboard
import com.lifeops.briefing.ui.SoloStatPresentation
import com.lifeops.briefing.ui.gymAccent
import com.lifeops.briefing.ui.gymFallbackStatPresentation
import com.lifeops.briefing.ui.notableEventDay
import com.lifeops.briefing.ui.notableEventTime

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
    attentionState = "risk", attentionSymbol = "◆", attentionLabel = "RISK",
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
    gymRing = GymRing(fill = 0.75f, color = "yellow", gymLast7d = 3, gymTarget = 4),
)

/** So that the setup screen shows where the counts go. */
private val SAMPLE_BADGES = DueBadges(overdue = 2, near = 3)

private val PREVIEW_SCREEN = Color(0xFF121417)
private val PREVIEW_MUTED = Color(0xFFAAB1B9)
private val PREVIEW_PANEL_INK = Color.White
private val PREVIEW_PANEL_MUTED = Color(0xFFC3C8CE)
private val PANEL_SHAPE = RoundedCornerShape(WIDGET_INNER_RADIUS_DP.dp)

private fun previewSp(base: Float, scale: Float) = scaledSp(base, scale).sp

/** One line of preview text, at the widget's scale. */
@Composable
private fun PreviewText(
    text: String, sp: Float, scale: Float, color: Color = PREVIEW_PANEL_INK,
    bold: Boolean = true, maxLines: Int = 1, modifier: Modifier = Modifier,
) {
    Text(
        text = text, color = color, fontSize = previewSp(sp, scale), maxLines = maxLines,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** A charcoal panel on the screen colour. */
@Composable
private fun Panel(modifier: Modifier = Modifier.fillMaxWidth(), content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier.clip(PANEL_SHAPE).background(Sign.PanelColor).padding(horizontal = 10.dp, vertical = 6.dp),
        content = content,
    )
}

@Composable
private fun SampleNote() {
    Text(text = "Sample data — nothing's synced to this widget yet", color = PREVIEW_MUTED, fontSize = 11.sp)
}

@Composable
internal fun WidgetPreview(
    state: BriefingState?,
    nextTasks: NextTasksState?,
    config: WidgetDisplayConfig,
    cadence: SocialCadence,
    ruleLabels: Map<String, String>,
    badges: DueBadges = DueBadges(),
) {
    val usingSample = state?.fetchedAtEpochMillis == null
    val previewState = if (usingSample) SAMPLE_STATE else state
    val previewTasks = if (usingSample) SAMPLE_TASKS else (nextTasks ?: NextTasksState.empty())
    val scale = config.scale
    val counts = if (usingSample) SAMPLE_BADGES else badges
    val ranked = rankedTasks(previewTasks.tasks, System.currentTimeMillis())
    // The widget's own plan, without its size gating: a freshly placed widget
    // is small, and hiding what was just switched on would contradict the list.
    val plan = sectionPlan(config.sectionOrder, config.hiddenSections)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(WIDGET_OUTER_RADIUS_DP.dp))
            .background(PREVIEW_SCREEN)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (usingSample) SampleNote()
        if (plan.showBadge) {
            PreviewHeader(previewState, plan.dotsInline, scale)
            PreviewBadges(counts)
        }

        for (group in plan.groups) {
            if (group.first() in TILE_SECTIONS) {
                val withData = group.filter { hasTileData(it, previewState, previewTasks.gymRing) }
                if (withData.isNotEmpty()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // The ring keeps its own width; the tiles share the rest.
                        withData.forEach {
                            if (it == WidgetSection.GYM_RING) {
                                PreviewGym(previewState, previewTasks.gymRing, ruleLabels["gym"], scale)
                            } else {
                                PreviewTile(it, previewState, config, Modifier.weight(1f))
                            }
                        }
                    }
                }
                continue
            }
            when (group.first()) {
                WidgetSection.NEWS -> Unit // a Combo cell only
                WidgetSection.SEVERITY_DOTS -> problemDomains(previewState.reasons)?.let {
                    PreviewText(it, DOMAIN_FONT_SP, scale, maxLines = 2)
                }
                WidgetSection.GYM_RING, WidgetSection.MONEY_TILE, WidgetSection.COURSEWORK_TILE,
                WidgetSection.SLEEP_TILE -> Unit // drawn above
                WidgetSection.WEATHER -> PreviewWeatherCard(widgetWeather(null, previewTasks, previewState), scale)
                WidgetSection.SOCIAL -> PreviewSocialRow(socialItems(previewState, ruleLabels, cadence), scale)
                WidgetSection.BRIEFING_PARAGRAPH ->
                    PreviewText(previewState.text.orEmpty(), 13f, scale, bold = false, maxLines = 3)
                WidgetSection.TODAY_EVENTS -> if (previewTasks.events.isNotEmpty()) Panel {
                    PreviewText("Today", HEADING_FONT_SP, scale, PREVIEW_PANEL_MUTED)
                    topKeepingOrder(previewTasks.events, EVENTS_HARD_CEILING) { eventRank(it.priority) }.forEach { event ->
                        PreviewText(listOfNotNull(eventTime(event), event.title).joinToString("  "), 13f, scale)
                    }
                }
                WidgetSection.UP_NEXT -> if (previewTasks.tasks.isNotEmpty()) Panel {
                    PreviewText("Up next", HEADING_FONT_SP, scale, PREVIEW_PANEL_MUTED)
                    if (!plan.showBadge) PreviewBadges(counts)
                    ranked.take(MIN_TASKS_SHOWN).forEach { PreviewTaskRow(it, scale) }
                }
                WidgetSection.NOTABLE_EVENTS -> Panel {
                    PreviewText("Coming up", HEADING_FONT_SP, scale, PREVIEW_PANEL_MUTED)
                    if (previewState.notableEvents.isEmpty()) {
                        PreviewText("Nothing scheduled", 13f, scale, PREVIEW_PANEL_MUTED, bold = false)
                    } else {
                        topKeepingOrder(previewState.notableEvents, COMBO_EVENTS_SHOWN) { eventRank(it.priority) }.forEach {
                            PreviewText(it.title, NOTABLE_TITLE_SP, scale)
                            PreviewText(listOfNotNull(notableEventDay(it), notableEventTime(it)).joinToString(" "),
                                NOTABLE_WHEN_SP, scale, PREVIEW_PANEL_MUTED, bold = false)
                        }
                    }
                }
            }
        }
    }
}

/** The sign: "All clear" beside the + on a quiet day, else the state and its problem domains. */
@Composable
private fun PreviewHeader(state: BriefingState, showDomains: Boolean, scale: Float) {
    if (isQuietSign(state, emptyList())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PreviewText(if (state.attentionState == null) "LifeOps" else "All clear", DEFAULT_SP, scale, PREVIEW_MUTED,
                modifier = Modifier.weight(1f))
            PreviewAdd(scale)
        }
        return
    }
    val quiet = state.attentionState.equals("ok", ignoreCase = true)
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                PreviewText(
                    if (quiet) "All clear" else "${state.attentionSymbol ?: "●"} ${state.attentionLabel.orEmpty()}",
                    BASE_BADGE_FONT_SP, scale,
                    if (quiet) PREVIEW_PANEL_INK else Sign.severityAccent(state.attentionState?.lowercase()),
                )
                problemDomains(state.reasons)?.takeIf { showDomains }?.let {
                    PreviewText(it, DOMAIN_FONT_SP, scale, bold = false)
                }
            }
            PreviewAdd(scale)
        }
    }
}

@Composable
private fun PreviewAdd(scale: Float) {
    Box(Modifier.size(addButtonDp(scale).dp), contentAlignment = Alignment.Center) {
        PreviewText("+", 22f, scale)
    }
}

@Composable
private fun PreviewTaskRow(task: NextTask, scale: Float) {
    Row(Modifier.fillMaxWidth().heightIn(min = TASK_ROW_HEIGHT_DP.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(WIDGET_TOUCH_DP.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(22.dp).border(2.dp, PREVIEW_PANEL_MUTED, CircleShape))
        }
        PreviewText(task.title, DEFAULT_SP, scale, bold = false)
    }
}

/** The ring track on a dark panel, as the widget card draws it. */
private val PREVIEW_PANEL_TRACK = Color(0x33FFFFFF)

/** The count inside its ring. */
@Composable
private fun PreviewRing(count: String, color: Color, scale: Float, fill: Float, done: Int, target: Int,
    track: Color = GYM_RING_SCREEN_TRACK) {
    Box(Modifier.size((36 * scale).dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val stroke = 4.dp.toPx()
            for (arc in gymArcs(fill, done, target)) {
                drawArc(if (arc.filled) color else track, arc.start, arc.sweep, useCenter = false,
                    topLeft = Offset(stroke / 2, stroke / 2), size = Size(size.width - stroke, size.height - stroke),
                    style = Stroke(stroke))
            }
        }
        PreviewText(count, WIDGET_MIN_TEXT_SP, scale)
    }
}

/** The ring with today's word under it, or the week's count when today is unknown. */
@Composable
private fun PreviewGym(state: BriefingState, ring: GymRing?, label: String?, scale: Float) {
    if (ring == null) {
        PreviewText("Gym ${state.gymLast7d}/${state.gymTarget}", DEFAULT_SP, scale, PREVIEW_MUTED, bold = false)
        return
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        PreviewRing("${ring.gymLast7d}/${ring.gymTarget}", gymRingColor(ring.color), scale, ring.fill, ring.gymLast7d, ring.gymTarget)
        PreviewText(tileWord(label) ?: gymStatus(ring), WIDGET_MIN_TEXT_SP, scale, PREVIEW_MUTED)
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

private val SAMPLE_HEADLINE = NewsItem("sample", "Kagi News", "Harbour bridge reopens after repairs", "", null)

/** The combo and strip presets, drawn from the widget's own [comboBoard]. */
@Composable
internal fun ComboGridPreview(
    state: BriefingState?,
    nextTasks: NextTasksState?,
    config: WidgetDisplayConfig,
    cadence: SocialCadence,
    ruleLabels: Map<String, String>,
    shape: ComboShape,
    badges: DueBadges = DueBadges(),
) {
    val usingSample = state?.fetchedAtEpochMillis == null
    val previewState = if (usingSample) SAMPLE_STATE else state
    val previewTasks = if (usingSample) SAMPLE_TASKS else (nextTasks ?: NextTasksState.empty())
    val scale = config.scale
    val weather = widgetWeather(null, previewTasks, previewState)
    val counts = if (usingSample) SAMPLE_BADGES else badges
    val upcomingOn = WidgetSection.NOTABLE_EVENTS in config.sectionOrder &&
        WidgetSection.NOTABLE_EVENTS !in config.hiddenSections
    val now = System.currentTimeMillis()
    val events = if (!upcomingOn) emptyList() else
        upcomingEvents(previewTasks.events, previewState.notableEvents, LocalDate.now())
    val tasks = if (upcomingOn) rankedTasks(previewTasks.tasks, now) else emptyList()
    val cells = comboCells(previewState, previewTasks, config, comboLayoutFor(shape.placed), ruleLabels, cadence,
        weather.temperatureF, SAMPLE_HEADLINE, counts)
    val board = comboBoard(cells, shape.placed, config.stripLayout, previewState.nudges.isNotEmpty())
    // As many rows as the widget has room for at this shape.
    val content = PreviewCombo(weather, ruleLabels, scale,
        pickUpcoming(tasks, events, if (shape == ComboShape.STRIP_TALL) 2 else COMBO_EVENTS_SHOWN, now), counts)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (usingSample) SampleNote()
        val card = Modifier
            .fillMaxWidth()
            .aspectRatio(shape.aspect)
            .clip(RoundedCornerShape(WIDGET_OUTER_RADIUS_DP.dp))
            .background(PREVIEW_SCREEN)
            .padding(comboInset(shape.placed.height))
        if (board?.eventRow == true) {
            Column(modifier = card, verticalArrangement = Arrangement.spacedBy(COMBO_GAP)) {
                if (board.row.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(COMBO_GAP),
                    ) { PreviewNodesAcross(board.row, content) }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (board.row.isEmpty()) Modifier.weight(1f)
                            else Modifier.height(STRIP_EVENTS_ROW_HEIGHT),
                        )
                        .clip(PANEL_SHAPE)
                        .background(Sign.PanelColor)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PreviewUpcoming(content.upcoming, previewState.nudges.firstOrNull(), scale, Modifier.weight(1f))
                    PreviewBadges(counts)
                    PreviewAdd(scale)
                }
            }
        } else {
            Row(modifier = card, horizontalArrangement = Arrangement.spacedBy(COMBO_GAP)) {
                PreviewNodesAcross(board?.row.orEmpty(), content)
            }
        }
        // A one-row strip with other cells has only the due counts, so say where the rest went.
        if (upcomingOn && shape == ComboShape.STRIP) {
            if (board?.eventRow != true) PreviewBadges(counts)
            if (board?.eventRow != true) Text(
                text = "Next task and event: shown when placed taller",
                color = PREVIEW_MUTED, fontSize = previewSp(11f, scale),
            )
        }
    }
}

/** The picked tasks and events, a line each. */
@Composable
private fun PreviewUpcoming(rows: List<UpcomingRow>, nudge: String?, scale: Float, modifier: Modifier = Modifier) {
    Column(modifier) {
        if (rows.isEmpty()) PreviewText(nudge ?: "Nothing scheduled", COMBO_TILE_VALUE_SP, scale)
        rows.forEach { row ->
            PreviewText(
                when (row) {
                    is UpcomingRow.Due -> "○ ${row.task.title}"
                    is UpcomingRow.Happening -> "${notableEventDay(row.event)}  ${row.event.title}"
                },
                COMBO_TILE_VALUE_SP, scale,
            )
        }
    }
}

/** Plain-Compose twin of [DueBadgesPill]. */
@Composable
private fun PreviewBadges(badges: DueBadges) {
    if (badges.none) return
    Row(
        Modifier.clip(RoundedCornerShape(8.dp)).background(Sign.PanelColor).padding(horizontal = 4.dp, vertical = 1.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        @Composable
        fun badge(icon: Int, count: Int, severity: String, words: String) {
            if (count == 0) return
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(icon), words, Modifier.size(12.dp), tint = Sign.severityAccent(severity))
                Spacer(Modifier.width(2.dp))
                Text("$count", color = PREVIEW_PANEL_INK, fontSize = WIDGET_MIN_TEXT_SP.sp, fontWeight = FontWeight.Bold)
            }
        }
        badge(R.drawable.ic_overdue, badges.overdue, "risk", overdueWords(badges.overdue))
        badge(R.drawable.ic_due_soon, badges.near, "watch", nearWords(badges.near))
    }
}

/** What every preview cell draws from. */
private data class PreviewCombo(
    val weather: WeatherInfo, val ruleLabels: Map<String, String>, val scale: Float,
    val upcoming: List<UpcomingRow>, val badges: DueBadges,
)

@Composable
private fun RowScope.PreviewNodesAcross(nodes: List<ComboNode>, content: PreviewCombo) {
    nodes.forEach { PreviewNode(it, content, Modifier.fillMaxHeight().weight(1f)) }
}

@Composable
private fun ColumnScope.PreviewNodesDown(nodes: List<ComboNode>, content: PreviewCombo) {
    nodes.forEach { PreviewNode(it, content, Modifier.fillMaxWidth().weight(1f)) }
}

@Composable
private fun PreviewNode(node: ComboNode, content: PreviewCombo, modifier: Modifier) {
    when (node) {
        is ComboNode.Cell -> PreviewCell(node.cell, content, modifier)
        is ComboNode.Row -> Row(modifier, horizontalArrangement = Arrangement.spacedBy(COMBO_GAP)) {
            PreviewNodesAcross(node.children, content)
        }
        is ComboNode.Column -> Column(modifier, verticalArrangement = Arrangement.spacedBy(COMBO_GAP)) {
            PreviewNodesDown(node.children, content)
        }
    }
}

@Composable
private fun PreviewCell(cell: ComboCell, content: PreviewCombo, modifier: Modifier) {
    val scale = content.scale
    val panel = modifier.clip(PANEL_SHAPE).background(Sign.PanelColor)
    if (cell.section == WidgetSection.NOTABLE_EVENTS) {
        Column(panel.padding(horizontal = 8.dp, vertical = 4.dp), Arrangement.Center) {
            PreviewBadges(content.badges)
            PreviewUpcoming(content.upcoming, null, scale)
        }
        return
    }
    if (cell.section == WidgetSection.WEATHER) {
        Row(
            modifier = panel.padding(4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PreviewText("${content.weather.temperatureF}°F", COMPACT_WEATHER_TEMP_SP, scale)
            Text(text = weatherEmoji(content.weather.condition), fontSize = previewSp(COMPACT_WEATHER_ICON_SP, scale))
        }
        return
    }
    // The full ring card: heading, count in the ring, today's word.
    val ring = cell.gymRing
    val done = cell.gymCompleted
    if (ring != null || (done != null && cell.gymTarget != null && cell.stat == null)) {
        Column(panel, Arrangement.Center, Alignment.CenterHorizontally) {
            PreviewText("GYM", WIDGET_MIN_TEXT_SP, scale, PREVIEW_PANEL_MUTED)
            if (ring != null) {
                PreviewRing("${ring.gymLast7d}/${ring.gymTarget}", gymRingColor(ring.color), scale, ring.fill, ring.gymLast7d, ring.gymTarget,
                    PREVIEW_PANEL_TRACK)
                PreviewText(tileWord(content.ruleLabels["gym"]) ?: gymStatus(ring), WIDGET_MIN_TEXT_SP, scale,
                    if (ring.color == "yellow" || ring.color == "red") gymAccent(ring.color) else PREVIEW_PANEL_MUTED)
            } else {
                val target = cell.gymTarget ?: 0
                PreviewRing("$done/$target", gymFallbackStatPresentation(done ?: 0, target).accent, scale,
                    if (target > 0) (done ?: 0).toFloat() / target else 0f, done ?: 0, target, PREVIEW_PANEL_TRACK)
            }
        }
        return
    }
    // As [ComboHeadlineTile] draws it.
    cell.headline?.let { story ->
        Column(panel.padding(horizontal = 8.dp, vertical = 4.dp), Arrangement.Center) {
            PreviewText(story.title, HEADLINE_SP, scale, maxLines = 2)
            PreviewText(story.outlet, WIDGET_MIN_TEXT_SP, scale, PREVIEW_PANEL_MUTED, bold = false)
        }
        return
    }
    val stat = cell.stat
    if (stat != null) PreviewStatCell(stat, scale, panel) else Spacer(modifier = modifier)
}

/** Plain-Compose twin of [SoloStatCard]'s label/value/status shape, as a combo cell. */
@Composable
private fun PreviewStatCell(stat: SoloStatPresentation, scale: Float, modifier: Modifier) {
    val aged = agedLabel(stat.label)
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(modifier = Modifier.weight(1f))
        PreviewText(aged.name, WIDGET_MIN_TEXT_SP, scale, PREVIEW_PANEL_MUTED)
        PreviewText(stat.value, 22f, scale)
        stat.secondary?.let { PreviewText(it, WIDGET_MIN_TEXT_SP, scale, PREVIEW_PANEL_MUTED) }
        if (aged.stale) PreviewText(aged.age.orEmpty(), WIDGET_MIN_TEXT_SP, scale, Signboard.Yellow)
        Spacer(modifier = Modifier.weight(1f))
        // As on the widget: a filled bar only when something needs attention.
        val alert = stat.accent != MONEY_SOLO_OK_ACCENT
        if (stat.status.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (alert) stat.accent else Color.Transparent)
                    .padding(vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                PreviewText(stat.status, WIDGET_MIN_TEXT_SP, scale, if (alert) Color(0xFF171A20) else stat.accent)
            }
        }
    }
}

/** Plain-Compose twin of [StatTile]. */
@Composable
private fun PreviewTile(
    section: WidgetSection, state: BriefingState, config: WidgetDisplayConfig, modifier: Modifier,
) {
    val scale = config.scale
    val severity = tileSeverity(section, state)
    val (word, value) = when (section) {
        WidgetSection.MONEY_TILE -> moneyStat(
            state.discretionaryDollars ?: state.discretionaryCurrentDollars ?: 0,
            state, config.moneyDisplayMode, config.ynabCategoryName, compact = true,
        ).let { it.label to it.value }
        WidgetSection.COURSEWORK_TILE -> "CLASS" to formatHours(state.courseworkHoursNext7d ?: 0.0)
        WidgetSection.SLEEP_TILE -> "SLEEP" to formatSleepDuration(state.sleepMinutes ?: 0)
        else -> "" to ""
    }
    val bg = when (severity) {
        "risk", "fucked" -> MONEY_TILE_RISK_BG
        "watch" -> MONEY_TILE_WATCH_BG
        else -> MONEY_SOLO_BG
    }
    val ink = Sign.tileInk(severity)
    val aged = agedLabel(word)
    Column(
        modifier = modifier
            .clip(PANEL_SHAPE)
            .background(bg)
            .padding(horizontal = 4.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PreviewText(aged.name, TILE_CAPTION_SP, scale, ink)
        PreviewText(value, BASE_TILE_VALUE_SP, scale, ink)
        if (aged.stale) PreviewText(aged.age.orEmpty(), TILE_CAPTION_SP, scale, ink)
    }
}

@Composable
private fun PreviewWeatherCard(weather: WeatherInfo, scale: Float) {
    val temperatureF = weather.temperatureF ?: return
    // Mirrors WeatherCard: temp+unit+hi/lo on the left, condition glyph+label on the right.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(PANEL_SHAPE)
            .background(WEATHER_BG)
            .padding(12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Two flat rows, as the widget draws them: a Column beside the big number broke in Glance.
        Column {
            Row(verticalAlignment = Alignment.Top) {
                PreviewText("$temperatureF", BASE_WEATHER_TEMP_SP, scale)
                PreviewText("°F", BASE_WEATHER_UNIT_SP, scale, bold = false)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                weather.highF?.let { PreviewText("↑$it°", BASE_WEATHER_HILO_SP, scale, PREVIEW_PANEL_MUTED, bold = false) }
                weather.lowF?.let { PreviewText("↓$it°", BASE_WEATHER_HILO_SP, scale, PREVIEW_PANEL_MUTED, bold = false) }
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(text = weatherEmoji(weather.condition), fontSize = previewSp(BASE_WEATHER_ICON_SP, scale))
            weather.condition?.let { PreviewText(it, BASE_WEATHER_CONDITION_SP, scale, bold = false) }
        }
    }
}

/** Plain-Compose twin of [SocialTile], side by side. */
@Composable
private fun PreviewSocialRow(items: List<SocialItem>, scale: Float) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items.forEach { item ->
            val metric = item.metric
            val bg = if (metric.bgColor == Color(0x00000000)) MONEY_SOLO_BG else metric.bgColor
            val ink = Sign.tileInk(metric.severity)
            val next = item.word ?: metric.daysUntil?.let { "${it}d next" }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(PANEL_SHAPE)
                    .background(bg)
                    .padding(horizontal = 4.dp, vertical = 5.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PreviewText(if (next == null) item.label else "${item.label} · ${metric.daysSince}d ago",
                    SOCIAL_NEXT_SP, scale, ink)
                PreviewText(next ?: "${metric.daysSince}d ago", SOCIAL_VALUE_SP, scale, ink)
            }
        }
    }
}
