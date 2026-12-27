package com.lifeops.briefing.ui

import android.content.Context
import com.lifeops.briefing.RoutineStatus
import com.lifeops.briefing.data.HistoryEventEntity
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.data.toIsoLocalDateTime
import com.lifeops.briefing.data.toRoutine
import com.lifeops.briefing.isSkipped
import com.lifeops.briefing.refreshGymStateForAllWidgets
import com.lifeops.briefing.refreshSocialStateForAllWidgets
import com.lifeops.briefing.status
import java.time.LocalDate
import java.time.LocalDateTime

/** A routine with what its history says about it today. */
data class RoutineView(
    val routine: RoutineEntity,
    val status: RoutineStatus,
    val skipped: Boolean,
    val doneDays: Set<LocalDate>,
    /** The rule script's own word and date, when it has them. */
    val label: String? = null,
    val next: LocalDate? = null,
    /** Whether history holds a skip that counts, whatever a script shows. */
    val loggedSkip: Boolean = skipped,
)

/** Reads and records routine history on this phone. Nothing here writes to an account. */
object RoutineLog {
    private fun skipDomain(routineId: String) = "${routineId}_skip"

    suspend fun load(db: LifeOpsDatabase, now: LocalDateTime = LocalDateTime.now()): List<RoutineView> {
        db.routineDao().insertIfAbsent(RoutineDefaults.ALL)
        return db.routineDao().getAll().map { routine ->
            val done = db.historyEventDao().getTimestampsIsoForDomain(routine.id)
            val skips = db.historyEventDao().getForDomain(skipDomain(routine.id)).map { it.toIsoLocalDateTime() }
            RoutineView(
                routine = routine,
                status = status(routine.toRoutine(), done, now),
                skipped = isSkipped(routine.timesPerWindow, routine.perDays, skips, done, now),
                doneDays = done.mapNotNull { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }.toSet(),
            )
        }.sortedWith(ORDER)
    }

    val ORDER: Comparator<RoutineView> = compareBy({ it.skipped || !it.status.due }, { it.routine.title })

    /** Returns the new event's id, for undo. */
    suspend fun record(db: LifeOpsDatabase, routineId: String, skipped: Boolean, atEpochMillis: Long = System.currentTimeMillis()): Long =
        db.historyEventDao().insert(
            HistoryEventEntity(
                domain = if (skipped) skipDomain(routineId) else routineId,
                timestampEpochMillis = atEpochMillis,
                eventType = if (skipped) HistoryEventEntity.EVENT_SKIPPED else HistoryEventEntity.EVENT_COMPLETED,
            ),
        )

    suspend fun mark(context: Context, routineId: String, skipped: Boolean): Long {
        val db = LifeOpsDatabase.getInstance(context)
        val id = record(db, routineId, skipped)
        refreshWidgets(context, db, routineId)
        return id
    }

    suspend fun undo(context: Context, routineId: String, eventId: Long) {
        val db = LifeOpsDatabase.getInstance(context)
        db.historyEventDao().deleteById(eventId)
        refreshWidgets(context, db, routineId)
    }

    private suspend fun refreshWidgets(context: Context, db: LifeOpsDatabase, routineId: String) {
        when (routineId) {
            "gym" -> refreshGymStateForAllWidgets(context, db, LocalDateTime.now())
            "partner", "friends" -> refreshSocialStateForAllWidgets(context, db, LocalDateTime.now())
        }
    }
}
