package com.lifeops.briefing.routines

import kotlin.coroutines.cancellation.CancellationException
import android.util.Log
import com.lifeops.briefing.data.hourSets
import android.content.Context
import com.lifeops.briefing.RoutineStatus
import com.lifeops.briefing.localTasksChanged
import com.lifeops.briefing.movedMillis
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.data.toRoutine
import com.lifeops.briefing.RoutineSummary
import com.lifeops.briefing.routineSummary
import com.lifeops.briefing.skippedOn
import com.lifeops.briefing.refreshGymStateForAllWidgets
import com.lifeops.briefing.refreshSocialStateForAllWidgets
import com.lifeops.briefing.status
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import com.lifeops.briefing.availability.RoutineGate
import com.lifeops.briefing.withDue
import java.time.LocalDateTime
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.withRule
import com.lifeops.briefing.without

private val WINDOW_TIME = DateTimeFormatter.ofPattern("EEE h:mm a", Locale.US)

/** "Tue 7:00 AM". */
fun windowTime(at: LocalDateTime): String = at.format(WINDOW_TIME)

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
    /** When it can be seen and ticked. */
    val gate: RoutineGate = RoutineGate(),
) {
    fun isOpen(now: LocalDateTime = LocalDateTime.now()): Boolean = gate.openAt(now)

    /** Once per period and done today: another "done" has nothing to add. */
    fun alreadyDone(today: LocalDate = LocalDate.now()): Boolean = routine.timesPerWindow == 1 && today in doneDays

    fun summary(today: LocalDate = LocalDate.now()): RoutineSummary =
        routineSummary(routine.timesPerWindow, routine.perDays, status, skipped, doneDays, today, skippedOn)
            .withRule(label, next, today)
}

/** The briefing without reasons for routines skipped, done today or not available now. */
fun BriefingState.quietFor(routines: List<RoutineView>, today: LocalDate = LocalDate.now()): BriefingState =
    without(routines.filter { it.skipped || today in it.doneDays || !it.isOpen() }.map { it.routine.id }.toSet())

/** Reads and records routine history on this phone. Nothing here writes to an account. */
object RoutineLog {
    suspend fun load(db: LifeOpsDatabase, now: LocalDateTime = LocalDateTime.now()): List<RoutineView> {
        val sets = db.hourSets()
        return db.liveRoutines().map { routine ->
            val done = db.routineDoneTimes(routine.id)
            val skips = db.routineSkipTimes(routine.id)
            val gate = RoutineGate.of(routine.constraintsJson, sets)
            val span = gate.span(now)
            // A window starts over each time it opens, whatever the count says.
            val skippedOn = if (gate.windowed) {
                span?.let { open -> skips.filter { LocalDateTime.parse(it) >= open.start }.maxOrNull() }
                    ?.let { LocalDate.parse(it.take(10)) }
            } else {
                skippedOn(routine.timesPerWindow, routine.perDays, skips, done, now)
            }
            val counted = status(routine.toRoutine(), done, now)
            val due = when {
                !gate.openAt(now) -> false
                gate.windowed -> !gate.answered(done, now)
                else -> counted.due
            }
            RoutineView(
                routine = routine,
                status = counted.withDue(due),
                gate = gate,
                label = span?.takeIf { due && skippedOn == null }?.let { "Due ${windowTime(it.end)}" },
                skipped = skippedOn != null,
                skippedOn = skippedOn,
                doneDays = done.mapNotNull { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }.toSet(),
            )
        }.sortedWith(order(now.toLocalDate()))
    }

    /** Whether deleting really removes it. A built-in is only switched off (see RoutineSwitch). */
    fun canDelete(routineId: String): Boolean = !RoutineDefaults.isBuiltIn(routineId)

    /** Removes the routine and keeps its history. Throws for a built-in. */
    suspend fun delete(db: LifeOpsDatabase, routineId: String) {
        require(canDelete(routineId)) { "$routineId cannot be deleted" }
        db.dropRoutine(routineId)
    }

    fun order(today: LocalDate): Comparator<RoutineView> =
        compareBy({ it.skipped || !it.status.due || today in it.doneDays }, { -it.priority }, { it.routine.title })

    /** The one way a routine is ticked or skipped here. Returns the mark for [undo],
     * or [NOTHING] when that day already had it. Throws
     * [com.lifeops.briefing.availability.NotAvailableException]
     * outside its window or before its start. [gate] carries what a rule script set. */
    suspend fun record(
        db: LifeOpsDatabase, routineId: String, skipped: Boolean, atEpochMillis: Long = System.currentTimeMillis(),
        gate: RoutineGate? = null,
    ): Long {
        val routine = db.routine(routineId)
        (gate ?: RoutineGate.of(routine?.constraintsJson, db.hourSets())).require(
            routine?.title ?: routineId,
            LocalDateTime.ofInstant(Instant.ofEpochMilli(atEpochMillis), ZoneId.systemDefault()),
        )
        val recorded = if (skipped) db.skipRoutine(routineId, dayOf(atEpochMillis))
        else db.tickRoutine(routineId, atEpochMillis)
        return if (recorded) atEpochMillis else NOTHING
    }

    /** Takes back what [record] returned [mark] for. */
    suspend fun undo(db: LifeOpsDatabase, routineId: String, mark: Long) {
        if (mark <= NOTHING) return
        val day = dayOf(mark)
        if (db.routineSeries(routineId).any { it.completed && it.completedAtEpochMillis == mark }) {
            db.untickRoutine(routineId, day)
        } else {
            db.unskipRoutineDay(routineId, day)
        }
    }

    /** Removes the newest skip, and older ones while history still holds the routine skipped. */
    suspend fun unskip(db: LifeOpsDatabase, routineId: String, now: LocalDateTime = LocalDateTime.now()) {
        do {
            val newest = db.routineSkipTimes(routineId).maxOrNull() ?: return
            db.unskipRoutineDay(routineId, LocalDate.parse(newest.take(10)))
        } while (load(db, now).any { it.routine.id == routineId && it.loggedSkip })
    }

    suspend fun unskip(context: Context, routineId: String) {
        val db = LifeOpsDatabase.getInstance(context)
        unskip(db, routineId)
        changed(context, db, routineId)
    }

    /** A completion's time before and after [moveTo]. */
    data class Moved(val from: Long, val to: Long)

    /** Moves the completion made on [from] to [to]. Null when there is none, or nothing changes. */
    suspend fun moveDay(
        db: LifeOpsDatabase, routineId: String, from: LocalDate, to: LocalDate,
        now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault(),
    ): Moved? {
        val done = db.routineDoneTimes(routineId).map {
            LocalDateTime.parse(it).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }.lastOrNull { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() == from } ?: return null
        val moved = Moved(done, movedMillis(done, to, now, zone))
        return moved.takeIf { from != to && moveTo(db, routineId, moved.from, moved.to) }
    }

    /**
     * Changes the time of the completion made at exactly [from], so nothing is
     * counted or done twice. False when there is no such completion, which makes
     * a repeat of the same move do nothing. A window or start date is not asked
     * about, as this corrects the record.
     */
    suspend fun moveTo(db: LifeOpsDatabase, routineId: String, from: Long, to: Long): Boolean =
        db.moveRoutineDone(routineId, from, to)

    suspend fun move(context: Context, routineId: String, from: LocalDate, to: LocalDate): Moved? {
        val db = LifeOpsDatabase.getInstance(context)
        val moved = moveDay(db, routineId, from, to) ?: return null
        changed(context, db, routineId)
        return moved
    }

    suspend fun moveBack(context: Context, routineId: String, moved: Moved) {
        val db = LifeOpsDatabase.getInstance(context)
        if (moveTo(db, routineId, moved.to, moved.from)) changed(context, db, routineId)
    }

    /**
     * Makes [day] done or not done; false when it already is. Ticking today asks
     * the window like any other tick; a past day is a correction, so it does not.
     */
    suspend fun setDay(
        db: LifeOpsDatabase, routineId: String, day: LocalDate, done: Boolean, gate: RoutineGate? = null,
        now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        val isDone = db.routineDoneTimes(routineId).any { LocalDate.parse(it.take(10)) == day }
        if (done == isDone) return false
        if (!done) {
            db.untickRoutine(routineId, day)
        } else if (day == Instant.ofEpochMilli(now).atZone(zone).toLocalDate()) {
            record(db, routineId, skipped = false, atEpochMillis = now, gate = gate)
        } else {
            db.tickRoutine(routineId, movedMillis(now, day, now, zone))
        }
        return true
    }

    suspend fun setDay(context: Context, routineId: String, day: LocalDate, done: Boolean, gate: RoutineGate? = null) {
        val db = LifeOpsDatabase.getInstance(context)
        if (setDay(db, routineId, day, done, gate)) changed(context, db, routineId)
    }

    suspend fun mark(context: Context, routineId: String, skipped: Boolean, gate: RoutineGate? = null): Long {
        val db = LifeOpsDatabase.getInstance(context)
        val id = record(db, routineId, skipped, gate = gate)
        changed(context, db, routineId)
        return id
    }

    suspend fun undo(context: Context, routineId: String, eventId: Long) {
        val db = LifeOpsDatabase.getInstance(context)
        undo(db, routineId, eventId)
        changed(context, db, routineId)
    }

    /** Widgets, reminders, the computer's copy and the rules catch up. */
    internal suspend fun changed(context: Context, db: LifeOpsDatabase, routineId: String) {
        when (routineId) {
            "gym" -> refreshGymStateForAllWidgets(context, db, LocalDateTime.now())
            "partner", "friends" -> refreshSocialStateForAllWidgets(context, db, LocalDateTime.now())
        }
        try {
            localTasksChanged(context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Recorded already; the next tick catches up.
            Log.w("RoutineLog", "could not refresh after a routine change", e)
        }
    }

    const val NOTHING = 0L
}
