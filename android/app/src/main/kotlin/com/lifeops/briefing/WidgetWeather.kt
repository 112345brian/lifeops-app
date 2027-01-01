package com.lifeops.briefing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalSize
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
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
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.ui.Signboard
import kotlin.math.min

// Matches the app's one established accent blue (the web panel's
// --md-primary-container / WidgetConfigActivity's LifeOpsDarkColors
// primaryContainer, both #2F4D80) instead of an unrelated blue lifted
// straight from the original reference mockup image -- confirmed
// 2026-07-13 that the old #3B4A78 didn't tie into anything else in the
// app's palette, it just happened to be close in hue.
internal val WEATHER_BG = Signboard.Blue

internal const val BASE_WEATHER_TEMP_SP = 40f

internal const val BASE_WEATHER_UNIT_SP = 16f

internal const val BASE_WEATHER_HILO_SP = 14f

internal const val BASE_WEATHER_ICON_SP = 34f

internal const val BASE_WEATHER_CONDITION_SP = 15f

// Scaled down from the full card's constants above -- CompactWeatherTile
// packs the same content (temp+unit, hi/lo, icon, condition label) into the
// true 2x1 footprint (110dp wide, matching every other single-stat preset --
// see weather_widget_info.xml). These sizes were already confirmed to fit
// without clipping at 110dp; only CONDITION_SP needed nudging down one more
// point, since the condition text label was the one piece still brushing
// up against the edge (confirmed 2026-07-13, live device: "it was
// literally fine except for that").
internal const val COMPACT_WEATHER_TEMP_SP = 24f

internal const val COMPACT_WEATHER_UNIT_SP = 11f

internal const val COMPACT_WEATHER_HILO_SP = 10f

// 1.3x the previous 20f/8f -- the icon+condition column read too small
// relative to the temp/hi-lo side once that side got its own weighted
// half of the card (confirmed 2026-07-13: "the sun icon and sunny need to
// be like 1.3x bigger").
internal const val COMPACT_WEATHER_ICON_SP = 26f

internal const val COMPACT_WEATHER_CONDITION_SP = 10f

/** Current conditions card: big current temp + unit + today's high/low on
 * the left, condition glyph + label on the right -- own dark-blue card
 * (distinct from the neutral GlanceTheme surface every other section uses)
 * since weather is meant to read as its own weather-app-style glanceable
 * unit, matching the reference design. Renders as a full-width standalone
 * row (NOT part of [TILE_SECTIONS]'s shared gym/money/coursework strip --
 * this card is wider than the ~100dp stat-tile width and reads better on
 * its own row, especially as the single-stat "LifeOps Weather" preset's
 * only content).
 *
 * ONE composable for every bucket, reading [LocalSize] directly to pick
 * BASE_WEATHER_* (roomy) vs COMPACT_WEATHER_* (sized to fit a true 2x1
 * without clipping) -- not two separately-maintained copies. That used to
 * be two near-identical functions (WeatherSection + CompactWeatherTile)
 * with independently hand-tuned magic numbers, which is precisely the
 * anti-pattern Google's own Glance docs warn against (developer.android.com/
 * develop/ui/compose/glance/build-ui: "a single composable that checks
 * LocalSize.current" over per-size duplicates) -- and the direct cause of
 * this session's repeated bugs, where a fix (hi/lo alignment, maxLines,
 * textAlign) landed in one copy and was forgotten in the other (confirmed
 * 2026-07-13: "research what is idiomatic" / "fix all that shit"). The
 * threshold matches bucketFor's own SMALL cutoff (MEDIUM_SIZE.height) so
 * this never disagrees with the rest of BriefingContent about what counts
 * as small.
 *
 * Takes plain values, not a BriefingState, so the caller can feed it from
 * whichever source is actually fresh -- see BriefingContent's WEATHER
 * branch: NextTasksState.weather (refreshed ~every 15 min, same pull as
 * gym_ring) is preferred over BriefingState's own weather fields (stale
 * until the once-daily briefing runs again). Before 2026-07-15 this only
 * ever read BriefingState, so a widget checked mid-afternoon still showed
 * whatever NOAA said that morning. */
@Composable
internal fun WeatherCard(
    temperatureF: Int?, weatherHighF: Int?, weatherLowF: Int?, weatherCondition: String?,
    scale: Float, modifier: GlanceModifier = GlanceModifier,
    // 0.dp from ComboGridContent -- see SeverityValueTile's cornerRadiusDp
    // doc for why an internal cell boundary must stay flat, not rounded.
    cornerRadiusDp: Dp = 12.dp,
    appPackage: String = "",
    // Defaults to bucketFor(LocalSize.current) -- the whole placed widget's
    // size -- which is correct for the standalone WEATHER row/preset. Inside
    // ComboGridContent, WEATHER is one cell sharing a row/column with
    // siblings, so its real available room is much smaller than the whole
    // widget; ComboGridContent passes its own compactCells verdict here
    // explicitly instead of letting this default fire (see ComboCell.compact
    // and the WEATHER branch of ComboGridContent's cell-building loop).
    compact: Boolean = bucketFor(LocalSize.current) == WidgetSizeBucket.SMALL,
    /** Too short for two lines: the temperature and its glyph alone. */
    oneLine: Boolean = false,
) {
    val temp = temperatureF ?: return
    if (oneLine) {
        Row(
            modifier = externalAppClick(modifier, OpenExternalAppAction.TARGET_WEATHER, appPackage)
                .cornerRadius(cornerRadiusDp).background(ColorProvider(WEATHER_BG)),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = "$temp° ${weatherEmoji(weatherCondition)}", maxLines = 1,
                style = TextStyle(fontWeight = FontWeight.Bold, fontSize = (COMPACT_WEATHER_TEMP_SP * scale).sp,
                    color = ColorProvider(Color.White)))
        }
        return
    }
    val tempSp = if (compact) COMPACT_WEATHER_TEMP_SP else BASE_WEATHER_TEMP_SP
    val unitSp = if (compact) COMPACT_WEATHER_UNIT_SP else BASE_WEATHER_UNIT_SP
    val hiloSp = if (compact) COMPACT_WEATHER_HILO_SP else BASE_WEATHER_HILO_SP
    val iconSp = if (compact) COMPACT_WEATHER_ICON_SP else BASE_WEATHER_ICON_SP
    val conditionSp = if (compact) COMPACT_WEATHER_CONDITION_SP else BASE_WEATHER_CONDITION_SP
    val cardPadding = if (compact) 10.dp else 12.dp
    val hiloGap = if (compact) 4.dp else 6.dp
    val iconGap = if (compact) 6.dp else 8.dp

    Row(
        modifier = externalAppClick(modifier, OpenExternalAppAction.TARGET_WEATHER, appPackage)
            // No width of its own: in a row of cells it takes its share and no more.
            .cornerRadius(cornerRadiusDp)
            .background(ColorProvider(WEATHER_BG))
            .padding(cardPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Two flat rows (temp+unit, then high/low side by side), NOT a Row
        // with a multi-line Column nested beside the big number -- that
        // shape looked right in WidgetConfigActivity's plain-Compose
        // preview but broke badly on the real Glance-rendered widget
        // (RemoteViews doesn't align mixed-height nested Row/Column
        // children the way Compose UI's preview does; confirmed
        // 2026-07-13, live device: "↑85°" floated in its own detached row
        // above "82°F↓65°" instead of stacking beside the number). Two
        // simple same-height rows is the reliable shape.
        //
        // At compact size this Column gets defaultWeight() (see below) so
        // it and the icon/condition column split the card roughly 50/50 --
        // at full size it stays unweighted and the icon column gets pushed
        // to the far right by its own trailing Spacer(defaultWeight())
        // instead, since the full card has room to spare either way.
        Column(modifier = if (compact) GlanceModifier.defaultWeight() else GlanceModifier) {
            // Glance's TextStyle has no baselineShift/superscript span --
            // there's no way to get a real raised-and-shrunk unit through
            // this API; Alignment.Top (aligning line-box tops, not
            // baselines) is the closest available approximation of a
            // top-right superscript (confirmed 2026-07-13, user's call
            // after trying Bottom).
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    text = "$temp",
                    style = TextStyle(fontWeight = FontWeight.Bold, fontSize = (tempSp * scale).sp,
                        color = ColorProvider(Color.White)),
                )
                Text(
                    text = "°F",
                    style = TextStyle(fontSize = (unitSp * scale).sp, color = ColorProvider(Color.White)),
                )
            }
            // Both on the same font size -- an earlier version had high
            // share a line with "°F" (so it used the unit's size) and low
            // sit alone below at its own smaller size; now that both are
            // side by side on one row, there's no reason for them to
            // differ (confirmed 2026-07-13, live device: high/low visibly
            // mismatched size).
            Row {
                weatherHighF?.let {
                    Text(text = "↑$it°", style = TextStyle(fontSize = (hiloSp * scale).sp,
                        color = ColorProvider(Color.White)))
                }
                if (weatherHighF != null && weatherLowF != null) {
                    Spacer(modifier = GlanceModifier.width(hiloGap))
                }
                weatherLowF?.let {
                    Text(text = "↓$it°", style = TextStyle(fontSize = (hiloSp * scale).sp,
                        color = ColorProvider(Color.White)))
                }
            }
        }
        // A fixed gap, not just defaultWeight()'s Spacer -- at a narrow
        // placed width (e.g. 2x1) there's little room left for
        // defaultWeight() to claim, so the icon/condition column ended up
        // pushed flush against the high/low text with no breathing room
        // (confirmed 2026-07-13, live device: "Mostly Sunny" nearly
        // touching "↓65°"). maxLines=1 + textAlign=Center on the condition
        // text stops a wrapped second line from reading as off-center --
        // Glance's Column only centers each Text's own bounding box, and an
        // unwrapped Text's bounding box is exactly as wide as its one line,
        // so a wrapped two-line label could look shifted relative to the
        // centered emoji above it.
        Spacer(modifier = GlanceModifier.width(iconGap))
        // Only push-right via an unweighted trailing Spacer at full size --
        // at compact size the icon/condition column instead gets its own
        // defaultWeight() below, splitting the card ~50/50 with the temp
        // side instead of just wrapping its own small content width
        // (confirmed 2026-07-13: "fill sunny to approximately half of the
        // 2x1 widget").
        if (!compact) {
            Spacer(modifier = GlanceModifier.defaultWeight())
        }
        Column(
            modifier = if (compact) GlanceModifier.defaultWeight() else GlanceModifier,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(text = weatherEmoji(weatherCondition),
                style = TextStyle(fontSize = (iconSp * scale).sp))
            weatherCondition?.let {
                Text(text = it, maxLines = 1, style = TextStyle(fontSize = (conditionSp * scale).sp,
                    color = ColorProvider(Color.White), textAlign = TextAlign.Center))
            }
        }
    }
}
