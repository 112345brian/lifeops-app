package com.lifeops.desktop

import androidx.compose.runtime.Composable
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import java.time.Instant

/** False until issue #28 draws the page; while false nothing lists it or leads there. */
internal const val TABLE_PAGE_READY = false

/** Every task in a table. [onOpenTask] shows one on the Tasks page. */
@Composable
internal fun TablePage(
    tasks: List<SyncTask>, commands: TaskCommands?, hours: WorkHours, now: Instant, busy: List<TimeSpan>,
    onOpenTask: (String) -> Unit,
) = Unit
