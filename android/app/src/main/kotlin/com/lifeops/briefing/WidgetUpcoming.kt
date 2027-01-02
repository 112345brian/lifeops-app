package com.lifeops.briefing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.dueBadges
import com.lifeops.briefing.scheduling.syncFits
import java.time.Instant
import java.time.ZoneId
import com.lifeops.briefing.scheduling.DueBadges
import com.lifeops.briefing.scheduling.UpcomingRow
import com.lifeops.briefing.ui.MainActivity

// The mixed task-and-event lines and the due counts, shared by every widget that
// shows what is coming. What goes in them is picked in shared's Upcoming.kt.

internal val LocalDueBadges = compositionLocalOf { DueBadges() }

/** The counts over every task on this phone and in [next], less those just [ticked]. */
internal fun phoneDueBadges(
    owned: List<OwnedTaskEntity>, next: NextTasksState?, hours: WorkHours, busy: List<TimeSpan>,
    ticked: Set<String> = emptySet(), now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault(),
): DueBadges {
    val tasks = owned.map { it.toSync() }
    return dueBadges(tasks, syncFits(tasks, hours, now, zone, busy),
        next?.remoteDue.orEmpty().filterNot { it.id in ticked }, now, zone)
}

/** One badge's line. */
internal const val BADGE_HEIGHT_DP = 18

internal fun overdueWords(count: Int) = if (count == 1) "1 overdue task" else "$count overdue tasks"

internal fun nearWords(count: Int) =
    if (count == 1) "1 task close to its deadline" else "$count tasks close to their deadline"

/** The overdue and close-to-due counts on a dark pill, side by side or [stacked]; nothing when both are zero. */
@Composable
internal fun DueBadgesPill(stacked: Boolean = false, modifier: GlanceModifier = GlanceModifier) {
    val badges = LocalDueBadges.current
    if (badges.none) return
    val pill = modifier.cornerRadius(8.dp).background(Sign.Header).padding(horizontal = 4.dp, vertical = 1.dp)
        .clickable(actionStartActivity<MainActivity>())
    val both = badges.overdue > 0 && badges.near > 0
    val overdue = @Composable {
        if (badges.overdue > 0) Badge(R.drawable.ic_overdue, badges.overdue, "risk", overdueWords(badges.overdue))
    }
    val near = @Composable {
        if (badges.near > 0) Badge(R.drawable.ic_due_soon, badges.near, "watch", nearWords(badges.near))
    }
    if (stacked) {
        Column(pill) { overdue(); near() }
    } else {
        Row(pill, verticalAlignment = Alignment.CenterVertically) {
            overdue()
            if (both) Spacer(GlanceModifier.width(6.dp))
            near()
        }
    }
}

@Composable
private fun Badge(icon: Int, count: Int, severity: String, words: String) {
    val tint = ColorProvider(day = Sign.severityAccent(severity), night = Sign.severityAccent(severity))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Image(ImageProvider(icon), words, GlanceModifier.size(12.dp), colorFilter = ColorFilter.tint(tint))
        Spacer(GlanceModifier.width(2.dp))
        Text("$count", maxLines = 1,
            style = TextStyle(fontWeight = FontWeight.Bold, fontSize = WIDGET_MIN_TEXT_SP.sp, color = Sign.HeaderInk))
    }
}

/** A task as one line, where there is no room for its tick. */
@Composable
internal fun TaskLine(task: NextTask, scale: Float, sp: Float, modifier: GlanceModifier = GlanceModifier) {
    Text(
        text = "○ ${task.title}", maxLines = 1, modifier = modifier,
        style = TextStyle(fontSize = scaledSp(sp, scale).sp, color = Sign.PanelInk),
    )
}

/** One picked row as a single line. */
@Composable
internal fun UpcomingLine(row: UpcomingRow, scale: Float, sp: Float, widthDp: Float, modifier: GlanceModifier = GlanceModifier) {
    when (row) {
        is UpcomingRow.Due -> TaskLine(row.task, scale, sp, modifier)
        is UpcomingRow.Happening -> NotableEventLine(row.event, scale, sp, widthDp, modifier)
    }
}

/**
 * The full widget's tasks and events in one list, for when their own sections do not both
 * fit. [tall] rows are a finger high and tasks keep their tick; otherwise each is a line.
 */
@Composable
internal fun UpcomingPanel(
    rows: List<UpcomingRow>, tasks: List<NextTask>, done: List<JustDone>, tall: Boolean, scale: Float,
    widthDp: Float, badges: Boolean,
) {
    val byId = done.associateBy { it.id }
    Box(GlanceModifier.fillMaxWidth().padding(top = 2.dp)) {
        Row(
            GlanceModifier.fillMaxWidth().cornerRadius(WIDGET_INNER_RADIUS_DP.dp).background(Sign.Board)
                .padding(horizontal = 8.dp, vertical = if (tall) 6.dp else 2.dp),
        ) {
            Column(GlanceModifier.defaultWeight()) {
                for (row in rows) {
                    if (!tall) {
                        UpcomingLine(row, scale, DEFAULT_SP, widthDp - 24)
                    } else when (row) {
                        is UpcomingRow.Due -> byId[row.task.id]?.let { DoneTaskRow(row.task, undo = !it.sent) }
                            ?: NextTaskRow(row.task, tasks.indexOf(row.task))
                        is UpcomingRow.Happening -> Column(
                            GlanceModifier.fillMaxWidth().height(TASK_ROW_HEIGHT_DP.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) { NotableEventChip(row.event, scale) }
                    }
                }
            }
            // Only without a header, which otherwise carries them.
            if (badges) DueBadgesPill(stacked = true)
        }
    }
}
