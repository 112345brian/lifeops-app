package com.lifeops.desktop

import androidx.compose.runtime.Composable
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import java.time.Instant

/** False until issue #27 draws the page; while false nothing lists it or leads there. */
internal const val PARTS_PAGE_READY = false

/** Tasks with parts, laid out by what comes first. [onOpenTask] shows one on the Tasks page. */
@Composable
internal fun PartsPage(
    tasks: List<SyncTask>, commands: TaskCommands?, hours: WorkHours, now: Instant, busy: List<TimeSpan>,
    onOpenTask: (String) -> Unit,
) = Unit
