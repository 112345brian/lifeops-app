package com.lifeops.briefing

import androidx.glance.layout.Box
import androidx.glance.action.clickable
import androidx.glance.ImageProvider
import androidx.glance.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.currentState
import androidx.glance.text.TextDecoration
import androidx.glance.GlanceModifier
import androidx.glance.LocalSize
import androidx.glance.action.actionParametersOf
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.ColumnScope
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.scheduling.eventRank
import com.lifeops.briefing.scheduling.topKeepingOrder
import com.lifeops.briefing.data.NotableEvent
import com.lifeops.briefing.data.TodayEvent
import com.lifeops.briefing.ui.Signboard
import java.time.LocalDateTime
import java.time.format.DateTimeParseException
import com.lifeops.briefing.ui.MONEY_SOLO_OK_ACCENT
import com.lifeops.briefing.ui.EVENT_TIME_FORMAT
import com.lifeops.briefing.ui.notableEventDay
import com.lifeops.briefing.ui.notableEventTime

/** Trailing "+N more" line for a truncated list -- so a cap (whether from
 * the widget's height budget or a server-side hard cap like
 * EVENTS_HARD_CEILING) is always VISIBLE as a cap, not indistinguishable
 * from "that's everything." A silent cut, even a correctly height-aware
 * one, still looks like a complete list unless it says otherwise. */
@Composable
internal fun OverflowIndicator(hiddenCount: Int) {
    if (hiddenCount <= 0) return
    Text(
        text = "+$hiddenCount more",
        style = TextStyle(color = Sign.PanelMuted),
    )
}

/** The black departure board that lists sit on, with a little space above it. */
@Composable
internal fun BoardColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(modifier = GlanceModifier.fillMaxWidth().padding(top = 4.dp)) {
        Column(modifier = GlanceModifier.fillMaxWidth().cornerRadius(WIDGET_INNER_RADIUS_DP.dp).background(Sign.Board).padding(horizontal = 10.dp, vertical = 6.dp), content = content)
    }
}

/** Today's real calendar events -- shown above "Up next" and independent of
 * the LLM-generated briefing text, since a $0 family event or anything not
 * framed as "at risk" would otherwise never surface (confirmed 2026-07-12:
 * a same-day BBQ went unmentioned because it wasn't a risk/deadline). This
 * is the deterministic "don't forget you have an obligation" line, not
 * advisory.
 *
 * [maxShown] comes from fitBlocks (shared across every
 * dynamic list enabled in this instance) rather than showing every event
 * unconditionally -- until 2026-07-15 this rendered the full list with NO
 * height-awareness at all, meaning enough events could already silently
 * push the freshness line off the bottom on their own, independent of
 * whatever fix UP_NEXT had received. */
@Composable
internal fun EventsSection(events: List<TodayEvent>, maxShown: Int) {
    val toShow = topKeepingOrder(events, maxShown) { eventRank(it.priority) }
    BoardColumn {
        BoardHeading("Today")
        // The time leads: after a long name it was the part cut off.
        for (event in toShow) {
            Row {
                eventTime(event)?.let {
                    Text(text = it, maxLines = 1,
                        style = TextStyle(fontWeight = FontWeight.Bold, color = Sign.PanelMuted))
                    Spacer(GlanceModifier.width(8.dp))
                }
                Text(text = event.title, maxLines = 1,
                    style = TextStyle(fontWeight = FontWeight.Bold, color = Sign.PanelInk))
            }
        }
        OverflowIndicator(events.size - toShow.size)
    }
}

@Composable
internal fun UpNextSection(
    tasks: List<NextTask>, maxTasks: Int,
    // Just ticked: kept in place, struck through, with Undo.
    done: List<JustDone> = justDone(currentState<Any?>() as? Preferences, System.currentTimeMillis()),
    // The due counts, for a widget with no header to carry them.
    badges: Boolean = false,
) {
    val all = withJustDone(tasks, done)
    // A list that fitted before a tick still fits with the ticked row back in it.
    val rows = if (maxTasks >= tasks.size) all.size else maxTasks

    val tasksToShow = all.take(minOf(rows, MAX_TASKS_HARD_CEILING))
    val byId = done.associateBy { it.id }
    BoardColumn {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(GlanceModifier.defaultWeight()) { BoardHeading("Up next") }
            if (badges) DueBadgesPill()
        }
        tasksToShow.forEachIndexed { index, task ->
            val ticked = byId[task.id]
            if (ticked == null) NextTaskRow(task, index) else DoneTaskRow(task, undo = !ticked.sent)
        }
        OverflowIndicator(all.size - tasksToShow.size)
    }
}

/** Upcoming, deterministic, infrequent/one-off calendar events (see
 * server-side notable_events.py's rolling-next-7-days window, NOT a fixed
 * calendar week) -- a haircut every 5 weeks, a doctor's appointment, a BBQ,
 * as opposed to [EventsSection]'s "every timed event TODAY regardless of
 * recurrence." Single composable branching on [LocalSize.current], matching
 * [WeatherCard]'s pattern (see the Android conventions doc: one composable
 * per section, not duplicated per-bucket copies) -- collapses to just the
 * soonest event at small sizes (the "LifeOps Events" solo preset's
 * 1x1/2x1 footprint), shows the fuller (height-budgeted) list otherwise.
 * [maxShown] is only consulted in the list path; it comes from
 * fitBlocks, shared with TODAY_EVENTS/UP_NEXT so all three
 * can't jointly overflow the widget.
 *
 * Renders an explicit empty state, rather than nothing at all, when
 * [events] is empty -- unlike money/weather/social (whose null fields only
 * ever mean "hasn't fetched yet," a transient bootstrap state), a genuinely
 * empty upcoming-events list is a normal, common, VALID result (most weeks
 * have zero one-off events), so the standalone "LifeOps Events" widget
 * previously just rendered as a permanent blank box whenever that was true
 * -- not a bug in the data, but a real gap in the widget (confirmed
 * 2026-07-15: "what if we don't have any events there? ... this widget
 * should be dynamic"). */
@Composable
internal fun NotableEventsSection(events: List<NotableEvent>, maxShown: Int, scale: Float) {
    val compact = bucketFor(LocalSize.current) == WidgetSizeBucket.SMALL
    if (events.isEmpty()) {
        if (compact) {
            SoloStatCard(label = "EVENTS", value = "None", status = "CLEAR",
                accent = MONEY_SOLO_OK_ACCENT, scale = scale, modifier = GlanceModifier.fillMaxSize())
        } else {
            BoardColumn {
                BoardHeading("Coming up")
                Text(
                    text = "Nothing scheduled",
                    style = TextStyle(color = Sign.PanelMuted),
                )
            }
        }
        return
    }
    if (compact) {
        // Same dark card/label/value/status-bar shape every other solo
        // single-stat preset now uses (SoloMoneyTile, SoloCourseworkTile,
        // SoloSleepTile, SocialFocusTile) -- until this change, this was
        // the one solo preset still rendering as plain unstyled Text,
        // inconsistent with the rest of the family (2026-07-15: "make the
        // ux of the unusual events consistent with the vibe for the other
        // widgets").
        SoloNotableEventTile(topKeepingOrder(events, 1) { eventRank(it.priority) }.first(), scale,
            modifier = GlanceModifier.fillMaxSize())
        return
    }
    val toShow = topKeepingOrder(events, maxShown) { eventRank(it.priority) }
    BoardColumn {
        BoardHeading("Coming up")
        for (event in toShow) {
            NotableEventChip(event, scale, modifier = GlanceModifier.fillMaxWidth().padding(top = 4.dp))
        }
        OverflowIndicator(events.size - toShow.size)
    }
}

// No severity dimension for a notable event (it's informational, not "at
// risk" like money/coursework) -- always the neutral/OK accent, same as
// SocialFocusTile's own "planned" (days-until known) case.
@Composable
internal fun SoloNotableEventTile(event: NotableEvent, scale: Float, modifier: GlanceModifier) {
    SoloStatCard(
        label = "EVENTS",
        value = event.title,
        status = event.weekday.take(3).uppercase(),
        accent = MONEY_SOLO_OK_ACCENT,
        scale = scale,
        modifier = modifier,
        // A name, not a figure: small enough to read on two lines.
        valueSp = 13f,
        valueLines = 2,
    )
}

// A row on the board, with no card of its own: one in the board's colour showed only as
// an indent.
@Composable
internal fun NotableEventChip(event: NotableEvent, scale: Float, modifier: GlanceModifier = GlanceModifier) {
    Row(
        modifier = modifier.padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The name has the whole width; when it is goes underneath.
        Column {
            Text(text = event.title, maxLines = 1, style = TextStyle(fontWeight = FontWeight.Bold,
                fontSize = scaledSp(NOTABLE_TITLE_SP, scale).sp, color = Sign.PanelInk))
            Text(
                text = listOfNotNull(notableEventDay(event), notableEventTime(event)).joinToString(" "),
                maxLines = 1,
                style = TextStyle(fontSize = scaledSp(NOTABLE_WHEN_SP, scale).sp, color = Sign.PanelMuted),
            )
        }
    }
}

@Composable
internal fun NextTaskRow(task: NextTask, index: Int = 0) {
    // The same circle as RoundCheck, drawn by hand: a Glance CheckBox is always square.
    Row(GlanceModifier.fillMaxWidth().height(TASK_ROW_HEIGHT_DP.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            GlanceModifier.width(WIDGET_TOUCH_DP.dp).height(TASK_ROW_HEIGHT_DP.dp).clickable(
                actionRunCallback<CompleteTaskAction>(actionParametersOf(
                    CompleteTaskAction.TASK_ID_KEY to task.id,
                    CompleteTaskAction.TITLE_KEY to task.title,
                    CompleteTaskAction.INDEX_KEY to index,
                )),
            ),
            contentAlignment = Alignment.Center,
        ) {
            Image(ImageProvider(R.drawable.ic_round_check), "Done: ${task.title}", GlanceModifier.size(26.dp))
        }
        Text(text = task.title, maxLines = 1, style = TextStyle(color = Sign.PanelInk))
    }
}

/** A just-ticked task. [undo] goes once it has been sent where it cannot be reopened from. */
@Composable
internal fun DoneTaskRow(task: NextTask, undo: Boolean) {
    Row(GlanceModifier.fillMaxWidth().height(TASK_ROW_HEIGHT_DP.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            GlanceModifier.width(WIDGET_TOUCH_DP.dp).height(TASK_ROW_HEIGHT_DP.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("✓", style = TextStyle(fontWeight = FontWeight.Bold, fontSize = 20.sp, color = Sign.PanelMuted))
        }
        Text(
            text = task.title, maxLines = 1, modifier = GlanceModifier.defaultWeight(),
            style = TextStyle(color = Sign.PanelMuted, textDecoration = TextDecoration.LineThrough),
        )
        if (undo) {
            Box(
                GlanceModifier.width(UNDO_WIDTH_DP.dp).height(TASK_ROW_HEIGHT_DP.dp).clickable(
                    actionRunCallback<UndoTaskAction>(actionParametersOf(CompleteTaskAction.TASK_ID_KEY to task.id)),
                ),
                contentAlignment = Alignment.Center,
            ) {
                Text("Undo", style = TextStyle(fontWeight = FontWeight.Bold, color = Sign.PanelInk))
            }
        }
    }
}

private const val UNDO_WIDTH_DP = 56

/** "6:00 PM", or null if [event]'s start couldn't be parsed (malformed or missing: the
 * obligation is shown anyway, without one). */
internal fun eventTime(event: TodayEvent): String? = event.start?.let {
    try {
        LocalDateTime.parse(it).format(EVENT_TIME_FORMAT)
    } catch (e: DateTimeParseException) {
        null
    }
}

internal const val HEADING_FONT_SP = 12f

/** The muted heading of a list on the black board. */
@Composable
private fun BoardHeading(text: String) {
    Text(text = text, maxLines = 1,
        style = TextStyle(fontWeight = FontWeight.Bold, fontSize = HEADING_FONT_SP.sp, color = Sign.PanelMuted))
}

// Fixed sub-column widths for [NotableEventLine] -- see notableEventDay's
// doc for why these need to be real layout columns, not just consistent
// character counts. Not a real measurement (Glance/RemoteViews has no
// layout-measurement API, same caveat as maxTasksForHeight elsewhere in
// this file) -- just wide enough for "Sat"/"12:00 PM" at each caller's
// font size without starving the title column.
internal const val NOTABLE_EVENT_DAY_WIDTH_DP = 32

internal const val NOTABLE_EVENT_TIME_WIDTH_DP = 74

/** The least a title is worth keeping beside the time, and beside the day. */
private const val TITLE_BESIDE_TIME_DP = 100
private const val TITLE_BESIDE_DAY_DP = 100

/** The two lines of a [NotableEventChip]. */
internal const val NOTABLE_TITLE_SP = 15f
internal const val NOTABLE_WHEN_SP = 13f

/** [ComboEventsTile] and the strip's event row: day column, then
 * time column (both fixed-width, [FontFamily.Monospace] so the digits
 * themselves are equal-width too -- the same tabular-figure technique real
 * UIs use for numeric columns, since Glance's TextStyle has no
 * font-feature-settings/tabular-nums support to reach for directly), then
 * the title filling the rest of the row. Time-leading (day+time before
 * title) matches how real agenda/calendar widgets convey a scannable "when"
 * list. TODAY_EVENTS leads with a bare time; NOTABLE_EVENTS spans this whole
 * week, so it needs a day too. */
@Composable
internal fun NotableEventLine(
    event: NotableEvent, scale: Float, fontSp: Float, widthDp: Float, modifier: GlanceModifier = GlanceModifier,
) {
    // The name comes first: in a narrow place the time goes, then the day.
    val showDay = widthDp >= NOTABLE_EVENT_DAY_WIDTH_DP * scale + TITLE_BESIDE_DAY_DP
    val showTime = widthDp >=
        (NOTABLE_EVENT_DAY_WIDTH_DP + NOTABLE_EVENT_TIME_WIDTH_DP) * scale + TITLE_BESIDE_TIME_DP
    val monospaceStyle = TextStyle(fontWeight = FontWeight.Bold, fontSize = scaledSp(fontSp, scale).sp,
        fontFamily = FontFamily.Monospace, color = Sign.PanelMuted)
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        if (showDay) Text(text = notableEventDay(event), maxLines = 1, style = monospaceStyle,
            modifier = GlanceModifier.width((NOTABLE_EVENT_DAY_WIDTH_DP * scale).dp))
        notableEventTime(event)?.takeIf { showTime }?.let { time ->
            Text(text = time, maxLines = 1, style = monospaceStyle,
                modifier = GlanceModifier.width((NOTABLE_EVENT_TIME_WIDTH_DP * scale).dp))
        }
        Text(
            text = event.title,
            maxLines = 1,
            style = TextStyle(fontWeight = FontWeight.Bold, fontSize = scaledSp(fontSp, scale).sp,
                color = Sign.PanelInk),
        )
    }
}
