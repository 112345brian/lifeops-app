package com.lifeops.briefing.ui

import android.content.Context
import com.lifeops.briefing.RoutineStatus
import com.lifeops.briefing.data.HistoryEventEntity
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.data.toIsoLocalDateTime
import com.lifeops.briefing.data.toRoutine
import com.lifeops.briefing.RoutineSummary
import com.lifeops.briefing.routineSummary
import com.lifeops.briefing.skippedOn
import com.lifeops.briefing.refreshGymStateForAllWidgets
import com.lifeops.briefing.refreshSocialStateForAllWidgets
import com.lifeops.briefing.status
import java.time.LocalDate
import java.time.LocalDateTime
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.withRule
import com.lifeops.briefing.without

/** A routine with what its history says about it today. */
data class RoutineView(
    val routine: RoutineEntity,
    val status: RoutineStatus,
    val skipped: Boolean,
    val doneDays: Set<LocalDate>,
    val skippedOn: LocalDate? = null,
    /** The rule script's own word and date, when it has them. */
    val label: String? = null,
    val next: LocalDate? = null,
    /** Set by the rule script; higher sorts first. */
    val priority: Int = 0,
    /** Whether history holds a skip that counts, whatever a script shows. */
    val loggedSkip: Boolean = skipped,
) {
    /** Once per period and done today: another "done" has nothing to add. */
    fun alreadyDone(today: LocalDate = LocalDate.now()): Boolean = routine.timesPerWindow == 1 && today in doneDays

    fun summary(today: LocalDate = LocalDate.now()): RoutineSummary =
        routineSummary(routine.timesPerWindow, routine.perDays, status, skipped, doneDays, today, skippedOn)
            .withRule(label, next, today)
}

/**
 * [fresh] in the order already on screen, new routines last, so a row never moves
 * out from under the next swipe. Leaving the screen sorts again.
 */
fun keepOrder(shown: List<RoutineView>, fresh: List<RoutineView>): List<RoutineView> {
    val place = shown.withIndex().associate { it.value.routine.id to it.index }
    return fresh.sortedBy { place[it.routine.id] ?: place.size }
}

/** The briefing without reasons for routines already skipped or done today. */
fun BriefingState.quietFor(routines: List<RoutineView>, today: LocalDate = LocalDate.now()): BriefingState =
    without(routines.filter { it.skipped || today in it.doneDays }.map { it.routine.id }.toSet())

/** Reads and records routine history on this phone. Nothing here writes to an account. */
object RoutineLog {
    private fun skipDomain(routineId: String) = "${routineId}_skip"

    suspend fun load(db: LifeOpsDatabase, now: LocalDateTime = LocalDateTime.now()): List<RoutineView> {
        db.routineDao().insertIfAbsent(RoutineDefaults.ALL)
        return db.routineDao().getAll().map { routine ->
            val done = db.historyEventDao().getTimestampsIsoForDomain(routine.id)
            val skips = db.historyEventDao().getForDomain(skipDomain(routine.id)).map { it.toIsoLocalDateTime() }
            val skippedOn = skippedOn(routine.timesPerWindow, routine.perDays, skips, done, now)
            RoutineView(
                routine = routine,
                status = status(routine.toRoutine(), done, now),
                skipped = skippedOn != null,
                skippedOn = skippedOn,
                doneDays = done.mapNotNull { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }.toSet(),
            )
        }.sortedWith(order(now.toLocalDate()))
    }

    /** The built-ins are read by name (widget, nudges, gym plan) and seeded again on load. */
    fun canDelete(routineId: String): Boolean = RoutineDefaults.ALL.none { it.id == routineId }

    /** Removes the routine and keeps its history. Throws for a built-in. */
    suspend fun delete(db: LifeOpsDatabase, routineId: String) {
        require(canDelete(routineId)) { "$routineId cannot be deleted" }
        db.routineDao().deleteById(routineId)
    }

    fun order(today: LocalDate): Comparator<RoutineView> =
        compareBy({ it.skipped || !it.status.due || today in it.doneDays }, { -it.priority }, { it.routine.title })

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
