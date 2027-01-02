package com.lifeops.briefing.tasks

import com.lifeops.briefing.spentAs
import com.lifeops.briefing.sync.SyncTask

/** [this] with [millis] of it done, however much was tracked before. */
fun SyncTask.completedFor(millis: Long, now: Long): SyncTask {
    if (millis == spentDurationMillis) return this
    val (base, sessions) = spentAs(completedDurationMillis, spentJson, millis, "log:$now")
    return copy(completedDurationMillis = base, spentJson = sessions)
}
