package com.lifeops.briefing

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceModifier
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.lifeops.briefing.ui.MainActivity
import com.lifeops.briefing.ui.dollars
import java.time.LocalDateTime

private val STRIP_HEIGHT = 28.dp
/** Between the widget's edge and a panel, so the two corner radii stay concentric. */
private val STRIP_INSET = (WIDGET_OUTER_RADIUS_DP - WIDGET_INNER_RADIUS_DP).dp

/** A one-cell widget has no room to give up. */
internal fun tonightStripFits(width: Float, height: Float) = width >= 150 && height >= 100

/** [content] with tonight's budget above it while there is one; it is told it has that much less room. */
@Composable
internal fun WithTonight(context: Context, content: @Composable () -> Unit) {
    val version by PhoneCosts.version.collectAsState()
    val size = LocalSize.current
    // Read again whenever the costs or the clock's next boundary bump the version.
    val costs by produceState(emptyList<PlannedCost>(), version) { value = phoneDatedCosts(context) }
    val shown = tonight(costs, LocalDateTime.now())
    if (shown == null || !tonightStripFits(size.width.value, size.height.value)) {
        content()
        return
    }
    // One screen behind both; the content's own inset is the gap under the strip.
    Column(GlanceModifier.fillMaxSize().cornerRadius(WIDGET_OUTER_RADIUS_DP.dp).background(Sign.Screen)) {
        Box(GlanceModifier.fillMaxWidth().padding(start = STRIP_INSET, top = STRIP_INSET, end = STRIP_INSET)) {
            Box(
                GlanceModifier.fillMaxWidth().height(STRIP_HEIGHT).cornerRadius(WIDGET_INNER_RADIUS_DP.dp)
                    .background(Sign.Header).padding(horizontal = 10.dp, vertical = 4.dp)
                    .clickable(actionStartActivity<MainActivity>()),
            ) {
                Text("${shown.title}: ${dollars(shown.dollars)}", maxLines = 1,
                    style = TextStyle(color = Sign.HeaderInk, fontSize = 14.sp, fontWeight = FontWeight.Bold))
            }
        }
        Box(GlanceModifier.fillMaxWidth().defaultWeight()) {
            CompositionLocalProvider(
                LocalSize provides DpSize(size.width, size.height - STRIP_INSET - STRIP_HEIGHT), content = content)
        }
    }
}
