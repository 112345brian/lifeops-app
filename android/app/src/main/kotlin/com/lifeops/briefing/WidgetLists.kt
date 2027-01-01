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
        Column(modifier = GlanceModifier.fillMaxWidth().cornerRadius(10.dp).background(Sign.Board).padding(horizontal = 10.dp, vertical = 6.dp), content = content)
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
    val toShow = events.take(maxShown)
    BoardColumn {
        for (event in toShow) {
            Text(
                text = formatEventLine(event),
                maxLines = 1,
                style = TextStyle(
                    fontWeight = FontWeight.Bold,
                    color = Sign.PanelInk,
                ),
            )
        }
        OverflowIndicator(events.size - toShow.size)
    }
}

@Composable
internal fun UpNextSection(tasks: List<NextTask>, maxTasks: Int) {
    val tasksToShow = tasks.take(maxTasks)
    BoardColumn {
        Text(
            text = "Up next",
            style = TextStyle(
                fontWeight = FontWeight.Bold,
                color = Sign.PanelInk,
            ),
        )
        for (task in tasksToShow) {
            NextTaskRow(task)
        }
        OverflowIndicator(tasks.size - tasksToShow.size)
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
                Text(
                    text = "Coming up",
                    style = TextStyle(fontWeight = FontWeight.Bold, color = Sign.PanelInk),
                )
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
        SoloNotableEventTile(events.first(), scale, modifier = GlanceModifier.fillMaxSize())
        return
    }
    val toShow = events.take(maxShown)
    BoardColumn {
        Text(
            text = "Coming up",
            style = TextStyle(fontWeight = FontWeight.Bold, color = Sign.PanelInk),
        )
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

// Same rounded, tinted-background chip shape SocialTile/StatTile already
// use for the full combo widget's shared-row content, so a notable event
// reads as one consistent family of tile with the rest of the widget
// rather than a plain unstyled text line sitting next to them.
@Composable
internal fun NotableEventChip(event: NotableEvent, scale: Float, modifier: GlanceModifier = GlanceModifier) {
    Row(
        modifier = modifier
            .cornerRadius(10.dp)
            .background(Sign.Board)
            .padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = "📅", style = TextStyle(fontSize = (17f * scale).sp))
        Spacer(modifier = GlanceModifier.width(4.dp))
        // The name has the whole width; when it is goes underneath.
        Column {
            Text(text = event.title, maxLines = 1, style = TextStyle(fontWeight = FontWeight.Bold,
                fontSize = (NOTABLE_TITLE_SP * scale).sp, color = Sign.PanelInk))
            Text(
                text = listOfNotNull(notableEventDay(event), notableEventTime(event)).joinToString(" "),
                maxLines = 1,
                style = TextStyle(fontSize = (NOTABLE_WHEN_SP * scale).sp, color = Sign.Time),
            )
        }
    }
}

@Composable
internal fun NextTaskRow(task: NextTask) {
    // The same circle as RoundCheck, drawn by hand: a Glance CheckBox is always square. A done
    // task drops off the list on the next refresh, so only the open circle is ever shown.
    Row(GlanceModifier.fillMaxWidth().height(TASK_ROW_HEIGHT_DP.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            GlanceModifier.width(48.dp).height(TASK_ROW_HEIGHT_DP.dp).clickable(
                actionRunCallback<CompleteTaskAction>(actionParametersOf(CompleteTaskAction.TASK_ID_KEY to task.id)),
            ),
            contentAlignment = Alignment.Center,
        ) {
            Image(ImageProvider(R.drawable.ic_round_check), "Done: ${task.title}", GlanceModifier.size(26.dp))
        }
        Text(text = task.title, maxLines = 1, style = TextStyle(color = Sign.PanelInk))
    }
}

/** "Jane BBQ at Papa's @ 6:00 PM", or just the title if [event]'s start
 * couldn't be parsed (malformed/missing -- show the obligation anyway
 * rather than dropping it). */
internal fun formatEventLine(event: TodayEvent): String {
    val time = event.start?.let {
        try {
            LocalDateTime.parse(it).format(EVENT_TIME_FORMAT)
        } catch (e: DateTimeParseException) {
            null
        }
    }
    return if (time != null) "${event.title} @ $time" else event.title
}

// Fixed sub-column widths for [NotableEventLine] -- see notableEventDay's
// doc for why these need to be real layout columns, not just consistent
// character counts. Not a real measurement (Glance/RemoteViews has no
// layout-measurement API, same caveat as maxTasksForHeight elsewhere in
// this file) -- just wide enough for "Sat"/"12:00 PM" at each caller's
// font size without starving the title column.
internal const val NOTABLE_EVENT_DAY_WIDTH_DP = 32

internal const val NOTABLE_EVENT_TIME_WIDTH_DP = 70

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
 * list -- not [formatEventLine]'s trailing "@ time" (that convention fits
 * TODAY_EVENTS, a same-day list where a bare time is enough; NOTABLE_EVENTS
 * spans this whole week, so it needs a day too). */
@Composable
internal fun NotableEventLine(
    event: NotableEvent, scale: Float, fontSp: Float, widthDp: Float, modifier: GlanceModifier = GlanceModifier,
) {
    // The name comes first: in a narrow place the time goes, then the day.
    val showDay = widthDp >= NOTABLE_EVENT_DAY_WIDTH_DP * scale + TITLE_BESIDE_DAY_DP
    val showTime = widthDp >=
        (NOTABLE_EVENT_DAY_WIDTH_DP + NOTABLE_EVENT_TIME_WIDTH_DP) * scale + TITLE_BESIDE_TIME_DP
    val monospaceStyle = TextStyle(fontWeight = FontWeight.Bold, fontSize = (fontSp * scale).sp,
        fontFamily = FontFamily.Monospace, color = Sign.Time)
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
            style = TextStyle(fontWeight = FontWeight.Bold, fontSize = (fontSp * scale).sp,
                color = Sign.PanelInk),
        )
    }
}
