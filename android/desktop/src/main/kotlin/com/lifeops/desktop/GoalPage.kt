package com.lifeops.desktop

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import java.time.Instant

/** One goal: its steps, progress and timeline. */
@Composable
internal fun GoalPage(
    goalId: String, tasks: List<SyncTask>, commands: TaskCommands?, hours: WorkHours, now: Instant,
    onOpenTask: (String) -> Unit,
) {
    Text(tasks.firstOrNull { it.id == goalId }?.title.orEmpty())
}
