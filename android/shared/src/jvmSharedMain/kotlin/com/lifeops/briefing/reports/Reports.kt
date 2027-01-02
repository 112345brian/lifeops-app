package com.lifeops.briefing.reports

import com.lifeops.briefing.sync.SyncTask

/* Estimate against time spent (issue #36). All pure. */

/** The estimate of the work [this] holds itself; its parts have theirs. */
val SyncTask.ownEstimateMillis: Long get() = if (noOwnWork) 0L else estimatedDurationMillis

/** Sums over [tasks], each id counted once. */
data class WorkTotals(val tasks: Int, val done: Int, val estimateMillis: Long, val spentMillis: Long)

fun totals(tasks: Collection<SyncTask>): WorkTotals {
    val once = tasks.distinctBy { it.id }
    return WorkTotals(
        once.size, once.count { it.completed }, once.sumOf { it.ownEstimateMillis }, once.sumOf { it.spentDurationMillis },
    )
}

/** Finished tasks with time recorded, newest finish first and unknown ones last. */
fun estimateVsSpent(tasks: List<SyncTask>): List<SyncTask> = tasks.filter { it.completed && it.spentDurationMillis > 0 }
    .distinctBy { it.id }
    .sortedWith(compareByDescending<SyncTask> { it.completedAtEpochMillis ?: Long.MIN_VALUE }.thenBy { it.title })
