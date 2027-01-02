package com.lifeops.briefing.board

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalSize
import androidx.glance.appwidget.SizeMode
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.height
import androidx.glance.layout.size
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.lifeops.briefing.Sign
import com.lifeops.briefing.WIDGET_INNER_RADIUS_DP
import com.lifeops.briefing.WIDGET_OUTER_RADIUS_DP
import com.lifeops.briefing.WIDGET_TOUCH_DP

/** The scheduled widget: the cards of whichever scene its board shows now. */
class BoardWidget : GlanceAppWidget() {
    // The true placed size, which decides whether there is room for the header.
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        fun board() = BoardStore.board(context, BoardStore.boardFor(context, appWidgetId))
        val first = BoardData.view(context, board())
        val edit = Intent(context, BoardEditorActivity::class.java)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        provideContent {
            // A running session reads again when the board or its data changes.
            val revision by BoardStore.revision.collectAsState()
            val view by produceState(first, revision) { value = BoardData.view(context, board()) }
            GlanceTheme {
                BoardContent(view, GlanceModifier.clickable(actionStartActivity(edit)))
            }
        }
    }
}

class RefreshBoardAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        BoardRefresh.soon(context, force = true)
    }
}

private val TOUCH = WIDGET_TOUCH_DP.dp
private val HEADER_FROM = 110.dp

@Composable
internal fun BoardContent(view: BoardView, openEditor: GlanceModifier = GlanceModifier) {
    // The same board as the other widgets: white on black panels, on the screen colour.
    val text = Sign.PanelInk
    val muted = Sign.Muted
    Column(GlanceModifier.fillMaxSize().cornerRadius(WIDGET_OUTER_RADIUS_DP.dp).background(Sign.Screen)
        .padding((WIDGET_OUTER_RADIUS_DP - WIDGET_INNER_RADIUS_DP).dp)) {
        // A short widget gives all its room to the answer; the scheduled refresh still runs.
        if (LocalSize.current.height >= HEADER_FROM) {
            Row(GlanceModifier.fillMaxWidth().height(TOUCH).padding(start = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(
                    view.scenes.joinToString(" · ").ifEmpty { "Nothing scheduled now" },
                    GlanceModifier.defaultWeight().then(openEditor),
                    TextStyle(color = muted, fontSize = 12.sp, fontWeight = FontWeight.Bold), maxLines = 1,
                )
                Box(
                    GlanceModifier.size(TOUCH).semantics { contentDescription = "Refresh" }
                        .clickable(actionRunCallback<RefreshBoardAction>()),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("↻", style = TextStyle(color = muted, fontSize = 20.sp))
                }
            }
        }
        // A short widget has no header to say why it is empty, or to tap.
        if (view.cards.isEmpty() && view.errors.isEmpty() && LocalSize.current.height < HEADER_FROM) {
            Text("Nothing scheduled now", GlanceModifier.fillMaxWidth().padding(8.dp).then(openEditor),
                TextStyle(color = muted, fontSize = 13.sp))
        }
        LazyColumn(GlanceModifier.fillMaxSize()) {
            items(view.cards.size + view.errors.size) { index ->
                val card = view.cards.getOrNull(index)
                if (card == null) {
                    // On a panel: the risk colour is too pale to read on the day screen.
                    Column(GlanceModifier.fillMaxWidth().padding(bottom = 4.dp)) {
                        Text(view.errors[index - view.cards.size],
                            GlanceModifier.fillMaxWidth().cornerRadius(WIDGET_INNER_RADIUS_DP.dp)
                                .background(Sign.Board).padding(horizontal = 10.dp, vertical = 6.dp),
                            TextStyle(color = ColorProvider(Sign.severityAccent("risk")), fontSize = 12.sp))
                    }
                } else {
                    // The outer column is the gap: without it one card's lines run into the next.
                    Column(GlanceModifier.fillMaxWidth().padding(bottom = 4.dp).then(openEditor)) {
                        Column(GlanceModifier.fillMaxWidth().cornerRadius(WIDGET_INNER_RADIUS_DP.dp).background(Sign.Board)
                            .padding(horizontal = 10.dp, vertical = 6.dp)) {
                            if (card.title.isNotEmpty()) {
                                Text(card.title, style = TextStyle(color = Sign.PanelMuted, fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold), maxLines = 1)
                            }
                            card.headline?.let {
                                Text(it, style = TextStyle(color = text, fontSize = 28.sp, fontWeight = FontWeight.Bold),
                                    maxLines = 1)
                            }
                            // Glance drops a column's children past the tenth.
                            card.lines.chunked(10).forEach { group ->
                                Column(GlanceModifier.fillMaxWidth()) {
                                    group.forEach {
                                        Text(it, style = TextStyle(color = text, fontSize = 13.sp), maxLines = 2)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

class BoardWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = BoardWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        BoardRefresh.start(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        BoardRefresh.stop(context)
    }
}
