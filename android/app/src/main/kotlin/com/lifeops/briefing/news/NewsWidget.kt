package com.lifeops.briefing.news

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.lifeops.briefing.Sign
import com.lifeops.briefing.WIDGET_OUTER_RADIUS_DP
import com.lifeops.briefing.DailyBriefingStore
import com.lifeops.briefing.LifeOpsComputeWorker
import com.lifeops.briefing.daily.NewsItem
import com.lifeops.briefing.daily.headlines
import java.time.Instant

private const val TITLE_SP = 13
private const val SOURCE_SP = 11
/** Below this a row has room for one line of title over its source. */
private const val TALL_DP = 80

private fun titleLines(heightDp: Float) = if (heightDp < TALL_DP) 1 else 2

/** Whether one line of title has room for its source under it. */
private fun showsSource(heightDp: Float, fontScale: Float) =
    heightDp >= (TITLE_SP + SOURCE_SP) * 1.35f * fontScale + 20

/** How many headlines fit whole: fewer in a small widget, never smaller text. */
internal fun headlineRows(heightDp: Float, fontScale: Float): Int {
    val row = (titleLines(heightDp) * TITLE_SP + SOURCE_SP) * 1.35f * fontScale + 8
    return ((heightDp - 12) / row).toInt().coerceAtLeast(1)
}

class NewsWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val version by HeadlineStore.version.collectAsState()
            val (items, hasSources, read) = remember(version) {
                val settings = DailyBriefingStore.settings(context)
                val cache = HeadlineStore.read(context)
                Triple(
                    headlines(cache, settings, Instant.now()), settings.widgetFeeds().isNotEmpty(),
                    // A new key expires the cache but keeps what it read.
                    cache.fetchedAt != null || cache.items.isNotEmpty(),
                )
            }
            NewsContent(items, hasSources, read)
        }
    }
}

@Composable
internal fun NewsContent(items: List<NewsItem>, hasSources: Boolean, read: Boolean = true) {
    val height = LocalSize.current.height.value
    val fontScale = LocalContext.current.resources.configuration.fontScale
    // One panel that is the whole widget, as the single-stat widgets.
    val card = GlanceModifier.fillMaxSize().cornerRadius(WIDGET_OUTER_RADIUS_DP.dp)
        .background(ColorProvider(Sign.PanelColor)).padding(horizontal = 10.dp, vertical = 6.dp)
    val muted = TextStyle(color = Sign.PanelMuted, fontSize = SOURCE_SP.sp)
    if (!hasSources || items.isEmpty()) {
        Box(card, contentAlignment = Alignment.Center) {
            val why = when {
                !hasSources -> "Turn on a news source"
                read -> "Nothing new"
                else -> "Waiting for headlines"
            }
            Text(why, style = muted)
        }
        return
    }
    Column(card) {
        // Ten is the most a Glance column holds.
        items.take(headlineRows(height, fontScale).coerceAtMost(10)).forEach { item ->
            val open = openStory(item.url)
            val row = GlanceModifier.fillMaxWidth().padding(vertical = 4.dp)
            Column(if (open == null) row else row.clickable(actionStartActivity(open))) {
                Text(
                    item.title,
                    style = TextStyle(color = Sign.PanelInk, fontSize = TITLE_SP.sp, fontWeight = FontWeight.Medium),
                    maxLines = titleLines(height),
                )
                if (showsSource(height, fontScale)) Text(item.outlet, style = muted, maxLines = 1)
            }
        }
    }
}

class NewsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = NewsWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        LifeOpsComputeWorker.schedulePeriodic(context)
        LifeOpsComputeWorker.enqueueOnce(context)
    }
}
