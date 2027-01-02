package com.lifeops.briefing

import com.lifeops.briefing.data.HistoryEventEntity
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.routines.dayOf
import com.lifeops.briefing.routines.ensureRoutineTask
import com.lifeops.briefing.routines.routineDoneTimes
import com.lifeops.briefing.routines.routineSkipTimes
import com.lifeops.briefing.routines.skipRoutine
import com.lifeops.briefing.routines.tickRoutine
import java.time.LocalDateTime
import java.time.ZoneId

/* Routine history as the app records it, for tests. */

fun localMillis(text: String): Long = LocalDateTime.parse(text).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

/** Done at [at], a local date and time. */
suspend fun LifeOpsDatabase.tick(id: String, at: String) = tickRoutine(id, localMillis(at))

suspend fun LifeOpsDatabase.doneMillis(id: String): List<Long> =
    routineDoneTimes(id).map(::localMillis)

suspend fun LifeOpsDatabase.skipCount(id: String): Int = routineSkipTimes(id).size

/** One line of history as it is recorded now: a tick or skip of a routine's task, or a row
 * in the history table for a domain that is no routine. */
suspend fun LifeOpsDatabase.log(domain: String, atMillis: Long) {
    val id = domain.removeSuffix("_skip")
    if (ensureRoutineTask(id) == null) {
        historyEventDao().insert(HistoryEventEntity(domain = domain, timestampEpochMillis = atMillis, eventType = "completed"))
        return
    }
    if (domain == id) tickRoutine(id, atMillis) else skipRoutine(id, dayOf(atMillis))
}

suspend fun LifeOpsDatabase.log(domain: String, at: LocalDateTime) =
    log(domain, at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
