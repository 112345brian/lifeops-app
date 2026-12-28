package com.lifeops.briefing.ui

import com.lifeops.briefing.withoutRoutines
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.offIds
import android.content.Context
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.BriefingStore
import com.lifeops.briefing.LifeOpsComputeWorker
import com.lifeops.briefing.tasks.todayTasks
import com.lifeops.briefing.toSync
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.OwnedTaskEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

/**
 * Read/write model backing the Today and Attention screens: the same stored summary the
 * widgets draw ([com.lifeops.briefing.BriefingStore]), so both always agree.
 */
data class TodayData(
    val briefing: BriefingState,
    val nextTasks: NextTasksState,
    /** false until a summary has been worked out: [briefing] and [nextTasks] being empty
     * then says nothing about what is due. */
    val computed: Boolean,
) {
    companion object {
        val EMPTY = TodayData(BriefingState.empty(), NextTasksState(tasks = emptyList()), computed = false)
    }
}

/** [todayTasks] over the tasks kept on this phone. */
fun withLocalTasks(
    next: NextTasksState, owned: List<OwnedTaskEntity>, hours: WorkHours,
    now: Long = System.currentTimeMillis(), busy: List<TimeSpan> = emptyList(),
): NextTasksState =
    todayTasks(next, owned.map { it.toSync() }, hours, Instant.ofEpochMilli(now), ZoneId.systemDefault(), busy)

object TodayRepository {
    suspend fun load(context: Context): TodayData = withContext(Dispatchers.IO) {
        val stored = BriefingStore.read(context)
        val off = LifeOpsDatabase.getInstance(context).routineDao().offIds()
        TodayData(
            (stored.briefing ?: BriefingState.empty()).withoutRoutines(off),
            (stored.nextTasks ?: NextTasksState(tasks = emptyList())).withoutRoutines(off),
            stored.computed,
        )
    }

    /** "Force refresh" / "refresh widget or briefing" quick action -- the
     * same one-time [LifeOpsComputeWorker] enqueue SettingsActivity's Save
     * button already performs (see that file), not a second manual-tick
     * mechanism. Routed through [LifeOpsComputeWorker.enqueueOnce] (KEEP)
     * so this can't race a concurrently-running periodic or other manual
     * tick over the same stored summary. */
    fun forceRefresh(context: Context) {
        LifeOpsComputeWorker.enqueueOnce(context)
    }
}
