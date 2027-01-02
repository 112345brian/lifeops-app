package com.lifeops.briefing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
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
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.lifeops.briefing.data.BriefingState

/** "Xd ago" / "Yd next" social cadence cards -- two independent
 * figures (social_input tracks them separately, same as PARTNER_TASK vs.
 * FRIENDS_TASK elsewhere in the app), so unlike the other stats this is not
 * just a raw number. Renders
 * standalone (not part of [TILE_SECTIONS]) for the same reason [WeatherCard]
 * does -- two paired numbers read better as their own row than squeezed
 * into the ~100dp gym/money/coursework/sleep tile width. Either figure can
 * be missing independently (e.g. no FRIEND_NAMES configured) without
 * hiding the other. Reuses [StatTile] itself (used to have its own
 * near-identical SocialStat composable with its own, mismatched font
 * sizes -- the icon read BIGGER than the value, inverted from every other
 * tile's "the number is the point" hierarchy; confirmed 2026-07-13 as an
 * oversight, not a deliberate difference, since the two composables were
 * structurally identical).
 *
 * When a plan already exists (social_input's has_partner/has_friend), the
 * full-size value says "next" instead of relying on a symbolic arrow. The
 * compact 1x1 preset keeps only the paired day counts because the explicit
 * copy would clip at that footprint.
 *
 * [stacked] renders the two chips as a vertical Column instead of a side-by-
 * side Row -- only used for the standalone single-stat "LifeOps Social"
 * preset (see the SOCIAL branch in BriefingContent), letting that widget's
 * default footprint be a single square cell instead of needing extra width
 * for two chips side by side (confirmed 2026-07-14: "the social widget to
 * stack the partner and friend values ... fit in a single 1x1 widget").
 * Uses shrunk font sizes/padding, not StatTile's defaults -- two full-size
 * stacked chips need ~100dp of height (confirmed 2026-07-13), but
 * social_widget_info.xml declares the literal sizing-formula floor for n=1
 * (40dp), the one value guaranteed to actually render as 1x1 rather than
 * rounding up to 2x2 (confirmed 2026-07-14, live device: 100dp still
 * showed "2x2" in the picker). Default-size chips would clip badly at 40dp. */
@Composable
internal fun SocialSection(state: BriefingState, scale: Float, stacked: Boolean = false) {
    val items = socialItems(state, LocalRuleLabels.current, LocalSocialCadence.current)
    if (stacked) {
        socialFocusItem(items)?.let { SocialFocusTile(it, scale, modifier = GlanceModifier.fillMaxSize()) }
    } else {
        Row(modifier = GlanceModifier.fillMaxWidth().padding(top = 4.dp)) {
            items.forEachIndexed { index, item ->
                if (index > 0) Spacer(modifier = GlanceModifier.width(6.dp))
                SocialTile(item.emoji, item.metric, scale, modifier = GlanceModifier.defaultWeight(), word = item.word)
            }
        }
    }
}

internal const val SOCIAL_VALUE_SP = 15f
internal const val SOCIAL_NEXT_SP = 11f

@Composable
internal fun SocialTile(
    emoji: String,
    metric: SocialMetric,
    scale: Float,
    modifier: GlanceModifier = GlanceModifier,
    compact: Boolean = false,
    word: String? = null,
) {
    val tileBg = if (metric.bgColor == Color(0x00000000)) {
        ColorProvider(MONEY_SOLO_BG)
    } else {
        ColorProvider(metric.bgColor)
    }
    Row(
        modifier = modifier
            .cornerRadius(10.dp)
            .background(tileBg)
            .padding(if (compact) 2.dp else 6.dp),
        horizontalAlignment = if (compact) Alignment.CenterHorizontally else Alignment.Start,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = emoji, style = TextStyle(fontSize = ((if (compact) 17f else 17f) * scale).sp))
        Spacer(modifier = GlanceModifier.width(if (compact) 2.dp else 4.dp))
        val ink = ColorProvider(Sign.tileInk(metric.severity))
        val value = TextStyle(
            fontWeight = FontWeight.Bold, fontSize = ((if (compact) 17f else SOCIAL_VALUE_SP) * scale).sp, color = ink)
        if (compact) {
            Text(text = metric.compactLabel, maxLines = 1, style = value)
        } else {
            // Two lines: "5d ago · 4d next" on one is cut off in half a row.
            Column {
                Text(text = if (word == null) "${metric.daysSince}d ago" else "${metric.daysSince}d",
                    maxLines = 1, style = value)
                (word ?: metric.daysUntil?.let { "${it}d next" })?.let {
                    Text(text = it, maxLines = 1,
                        style = TextStyle(fontSize = (SOCIAL_NEXT_SP * scale).sp, color = ink))
                }
            }
        }
    }
}

@Composable
internal fun SocialFocusTile(
    item: SocialItem, scale: Float, modifier: GlanceModifier = GlanceModifier,
    labelSp: Float = 8f, valueSp: Float = 22f, statusSp: Float = 9f,
    cornerRadiusDp: Dp = 14.dp, statusVerticalPaddingDp: Dp = 5.dp,
) {
    val stat = socialStatPresentation(item)
    SoloStatCard(label = stat.label, value = stat.value, status = stat.status,
        accent = stat.accent, scale = scale, modifier = modifier,
        labelSp = labelSp, valueSp = valueSp, statusSp = statusSp,
        cornerRadiusDp = cornerRadiusDp, statusVerticalPaddingDp = statusVerticalPaddingDp)
}
