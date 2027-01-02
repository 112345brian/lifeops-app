package com.lifeops.briefing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceModifier
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.lifeops.briefing.data.BriefingState

/** "Xd ago" / "Yd next" social cadence cards -- two independent
 * figures (social_input tracks them separately, same as PARTNER_TASK vs.
 * FRIENDS_TASK elsewhere in the app), so unlike the other stats this is not
 * just a raw number. Renders standalone (not part of [TILE_SECTIONS]) for the
 * same reason [WeatherCard] does: two paired numbers read better as their own
 * row. Either figure can be missing without hiding the other. Each tile has
 * [StatTile]'s shape: who it is over its figure. With a plan (or a rule
 * script's word) the figure is "4d next" and the days since join the name.
 *
 * [stacked] is the standalone "LifeOps Social" preset, which shows only the
 * most actionable one: social_widget_info.xml declares a single cell. */
@Composable
internal fun SocialSection(state: BriefingState, scale: Float, stacked: Boolean = false) {
    val items = socialItems(state, LocalRuleLabels.current, LocalSocialCadence.current)
    if (stacked) {
        socialFocusItem(items)?.let { SocialFocusTile(it, scale, modifier = GlanceModifier.fillMaxSize()) }
    } else {
        Row(modifier = GlanceModifier.fillMaxWidth().padding(top = 4.dp)) {
            items.forEachIndexed { index, item ->
                if (index > 0) Spacer(modifier = GlanceModifier.width(6.dp))
                SocialTile(item.label, item.metric, scale, modifier = GlanceModifier.defaultWeight(), word = item.word)
            }
        }
    }
}

internal const val SOCIAL_VALUE_SP = 15f
internal const val SOCIAL_NEXT_SP = 11f

@Composable
internal fun SocialTile(
    label: String,
    metric: SocialMetric,
    scale: Float,
    modifier: GlanceModifier = GlanceModifier,
    word: String? = null,
) {
    val tileBg = if (metric.bgColor == Color(0x00000000)) {
        ColorProvider(MONEY_SOLO_BG)
    } else {
        ColorProvider(metric.bgColor)
    }
    val ink = ColorProvider(Sign.tileInk(metric.severity))
    val next = word ?: metric.daysUntil?.let { "${it}d next" }
    Column(
        modifier = modifier
            .cornerRadius(WIDGET_INNER_RADIUS_DP.dp)
            .background(tileBg)
            .padding(horizontal = 4.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = if (next == null) label else "$label \u00b7 ${metric.daysSince}d ago",
            maxLines = 1,
            style = TextStyle(fontWeight = FontWeight.Bold, fontSize = widgetSp(SOCIAL_NEXT_SP, scale).sp, color = ink),
        )
        Text(
            text = next ?: "${metric.daysSince}d ago",
            maxLines = 1,
            style = TextStyle(fontWeight = FontWeight.Bold, fontSize = widgetSp(SOCIAL_VALUE_SP, scale).sp, color = ink),
        )
    }
}

@Composable
internal fun SocialFocusTile(item: SocialItem, scale: Float, modifier: GlanceModifier = GlanceModifier) {
    val stat = socialStatPresentation(item)
    SoloStatCard(label = stat.label, value = stat.value, status = stat.status,
        accent = stat.accent, scale = scale, modifier = modifier)
}
