package com.lifeops.briefing

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn as ChoiceList
import androidx.compose.foundation.lazy.items as choices
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.lifecycle.lifecycleScope
import com.lifeops.briefing.availability.isAvailable
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.hourSets
import com.lifeops.briefing.scheduling.Prefer
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.Blocker
import com.lifeops.briefing.tasks.DefaultPartRules
import com.lifeops.briefing.ui.LifeOpsTheme
import com.lifeops.briefing.ui.ThemePref
import com.lifeops.briefing.ui.nextActions
import com.lifeops.briefing.ui.openTaskIntent
import com.lifeops.briefing.ui.wholesWithParts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/* The home screen widget for one chosen task and its parts (issue #31). */

private val DAY = DateTimeFormatter.ofPattern("EEE d MMM")

internal data class PartRow(
    val id: String,
    val title: String,
    /** Why it cannot be done yet, or when it is due; null when there is nothing to say. */
    val note: String?,
    /** One of the next actions. */
    val ready: Boolean,
)

internal sealed interface PartsWidgetModel {
    /** Nothing to list. A tap opens [taskId], where there is one. */
    data class Message(val title: String, val text: String, val taskId: String? = null) : PartsWidgetModel

    data class Parts(val id: String, val title: String, val summary: String, val rows: List<PartRow>) :
        PartsWidgetModel
}

/** What the widget shows of [chosen]: the next actions first, then the other open parts. Pure. */
internal fun partsWidgetModel(
    chosen: String?, tasks: List<SyncTask>, prefer: Prefer, now: Instant, zone: ZoneId,
): PartsWidgetModel {
    if (chosen == null) {
        return PartsWidgetModel.Message("LifeOps", "Long-press the widget and reconfigure it to choose a task")
    }
    val whole = tasks.find { it.id == chosen }
        ?: return PartsWidgetModel.Message("LifeOps", "This task is gone. Reconfigure the widget")
    fun message(text: String) = PartsWidgetModel.Message(whole.title, text, whole.id)
    if (whole.completed) return message("Done")
    val all = DefaultPartRules.allParts(chosen, tasks)
    if (all.isEmpty()) return message("No parts yet")
    val open = DefaultPartRules.openParts(chosen, tasks)
    if (open.isEmpty()) return message("All parts done")
    fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).format(DAY)
    fun note(task: SyncTask): String? {
        val blockers = DefaultPartRules.blockers(task.id, tasks)
        val outside = blockers.filterIsInstance<Blocker.WaitingOn>().firstOrNull()
        return when {
            outside != null -> "Waiting on ${outside.text}"
            blockers.isNotEmpty() -> "Blocked"
            !isAvailable(task.earliestStartEpochMillis, now.toEpochMilli()) ->
                "Starts ${day(task.earliestStartEpochMillis)}"
            else -> task.deadlineEpochMillis?.let { "Due ${day(it)}" }
        }
    }
    val next = nextActions(chosen, tasks, prefer, now, zone).distinctBy { it.id }
    val first = next.mapTo(mutableSetOf()) { it.id }
    val rows = next.map { PartRow(it.id, it.title, note(it), ready = true) } +
        open.filter { it.id !in first }.map { PartRow(it.id, it.title, note(it), ready = false) }
    val due = whole.deadlineEpochMillis?.let { " · Due ${day(it)}" }.orEmpty()
    return PartsWidgetModel.Parts(whole.id, whole.title, "${open.size} of ${all.size} left$due", rows)
}

/** Which task each placed widget shows. */
internal object PartsWidgetStore {
    /** Counts choices, so that a widget already composed draws the new one. */
    val revision = MutableStateFlow(0)

    private fun prefs(context: Context) = context.getSharedPreferences("parts_widget", Context.MODE_PRIVATE)
    private fun key(widget: Int) = "task:$widget"

    fun task(context: Context, widget: Int): String? = prefs(context).getString(key(widget), null)

    fun choose(context: Context, widget: Int, task: String) {
        prefs(context).edit().putString(key(widget), task).apply()
        revision.value++
    }

    fun forget(context: Context, widget: Int) {
        prefs(context).edit().remove(key(widget)).apply()
    }
}

class PartsWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val widget = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val db = LifeOpsDatabase.getInstance(context)
        val prefer = db.hourSets().prefer
        val first = db.ownedTaskDao().getAll()
        provideContent {
            val revision by PartsWidgetStore.revision.collectAsState()
            val chosen = remember(revision) { PartsWidgetStore.task(context, widget) }
            val rows = remember { db.ownedTaskDao().observeAll() }
            val tasks by rows.collectAsState(first)
            PartsWidgetContent(
                partsWidgetModel(chosen, tasks.map { it.toSync() }, prefer, Instant.now(), ZoneId.systemDefault()),
            )
        }
    }
}

@Composable
internal fun PartsWidgetContent(model: PartsWidgetModel) {
    val context = LocalContext.current
    fun open(id: String) = GlanceModifier.clickable(actionStartActivity(openTaskIntent(context, id)))
    val screen = GlanceModifier.fillMaxSize().cornerRadius(WIDGET_OUTER_RADIUS_DP.dp).background(Sign.Screen)
        .padding(8.dp)
    val heading = TextStyle(color = Sign.Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    val small = TextStyle(color = Sign.Muted, fontSize = 12.sp)
    when (model) {
        is PartsWidgetModel.Message -> Column(screen.then(model.taskId?.let { open(it) } ?: GlanceModifier)) {
            Text(model.title, style = heading, maxLines = 2)
            Text(model.text, style = small)
        }
        is PartsWidgetModel.Parts -> Column(screen) {
            Column(GlanceModifier.fillMaxWidth().then(open(model.id)).padding(bottom = 4.dp)) {
                Text(model.title, style = heading, maxLines = 1)
                Text(model.summary, style = small, maxLines = 1)
            }
            // Scrolls, so every size shows every part and no height has to be worked out.
            LazyColumn(GlanceModifier.fillMaxSize()) {
                items(model.rows.size) { index ->
                    val row = model.rows[index]
                    // The outer column is the gap between rows.
                    Column(GlanceModifier.fillMaxWidth().padding(bottom = 4.dp).then(open(row.id))) {
                        Column(
                            GlanceModifier.fillMaxWidth().cornerRadius(WIDGET_INNER_RADIUS_DP.dp)
                                .background(Sign.Board).padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text(
                                row.title, maxLines = 1,
                                style = TextStyle(
                                    color = if (row.ready) Sign.PanelInk else Sign.PanelMuted,
                                    fontSize = 14.sp, fontWeight = FontWeight.Bold,
                                ),
                            )
                            row.note?.let {
                                Text(it, maxLines = 1, style = TextStyle(color = Sign.PanelMuted, fontSize = 12.sp))
                            }
                        }
                    }
                }
            }
        }
    }
}

class PartsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = PartsWidget()

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        appWidgetIds.forEach { PartsWidgetStore.forget(context, it) }
    }
}

/** Chooses the task of one widget; the launcher opens it on placing and reconfiguring. */
class PartsWidgetConfigActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val widget = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget)
        // Backing out of a first placement removes the widget.
        setResult(Activity.RESULT_CANCELED, result)
        if (widget == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        enableEdgeToEdge()
        actionBar?.hide()
        ThemePref.load(this)
        val db = LifeOpsDatabase.getInstance(this)
        setContent {
            LifeOpsTheme(darkTheme = ThemePref.isDark()) {
                Surface(Modifier.fillMaxSize()) {
                    val rows = remember { db.ownedTaskDao().observeAll() }
                    val tasks by rows.collectAsState(null)
                    tasks?.let { all ->
                        PartsChooser(wholesWithParts(all.map { it.toSync() })) { choose(widget, it, result) }
                    }
                }
            }
        }
    }

    private fun choose(widget: Int, task: String, result: Intent) {
        PartsWidgetStore.choose(this, widget, task)
        lifecycleScope.launch {
            PartsWidget().update(
                applicationContext, GlanceAppWidgetManager(applicationContext).getGlanceIdBy(widget),
            )
            setResult(Activity.RESULT_OK, result)
            finish()
        }
    }
}

@Composable
private fun PartsChooser(wholes: List<SyncTask>, choose: (String) -> Unit) {
    ChoiceList(Modifier.fillMaxSize().safeDrawingPadding()) {
        item {
            androidx.compose.material3.Text(
                if (wholes.isEmpty()) "No task has parts yet. Add parts to a task first." else "Show the parts of",
                Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium,
            )
        }
        choices(wholes, key = { it.id }) { task ->
            androidx.compose.material3.Text(
                task.title, Modifier.fillMaxWidth().clickable { choose(task.id) }.padding(16.dp),
            )
        }
    }
}
