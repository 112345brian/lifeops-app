package com.lifeops.briefing.routines

import com.lifeops.briefing.data.hourSets
import com.lifeops.briefing.data.activeRoutines
import android.content.Context
import com.lifeops.briefing.RoutineStatus
import com.lifeops.briefing.localTasksChanged
import com.lifeops.briefing.movedMillis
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
    private fun skipDomain(routineId: String) = "${routineId}_skip"

    suspend fun load(db: LifeOpsDatabase, now: LocalDateTime = LocalDateTime.now()): List<RoutineView> {
        db.routineDao().insertIfAbsent(RoutineDefaults.ALL)
        val sets = db.hourSets()
        return db.routineDao().activeRoutines().map { routine ->
            val done = db.historyEventDao().getTimestampsIsoForDomain(routine.id)
            val skips = db.historyEventDao().getForDomain(skipDomain(routine.id)).map { it.toIsoLocalDateTime() }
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
        db.routineDao().deleteById(routineId)
    }

    fun order(today: LocalDate): Comparator<RoutineView> =
        compareBy({ it.skipped || !it.status.due || today in it.doneDays }, { -it.priority }, { it.routine.title })

    /** The one way a routine is ticked or skipped here. Returns the new event's id,
     * for undo. Throws [com.lifeops.briefing.availability.NotAvailableException]
     * outside its window or before its start. [gate] carries what a rule script set. */
    suspend fun record(
        db: LifeOpsDatabase, routineId: String, skipped: Boolean, atEpochMillis: Long = System.currentTimeMillis(),
        gate: RoutineGate? = null,
    ): Long {
        val routine = db.routineDao().getById(routineId)
        (gate ?: RoutineGate.of(routine?.constraintsJson, db.hourSets())).require(
            routine?.title ?: routineId,
            LocalDateTime.ofInstant(Instant.ofEpochMilli(atEpochMillis), ZoneId.systemDefault()),
        )
        return db.historyEventDao().insert(
            HistoryEventEntity(
                domain = if (skipped) skipDomain(routineId) else routineId,
                timestampEpochMillis = atEpochMillis,
                eventType = if (skipped) HistoryEventEntity.EVENT_SKIPPED else HistoryEventEntity.EVENT_COMPLETED,
            ),
        )
    }

    /** Removes the newest skip, and older ones while history still holds the routine skipped. */
    suspend fun unskip(db: LifeOpsDatabase, routineId: String, now: LocalDateTime = LocalDateTime.now()) {
        do {
            val newest = db.historyEventDao().getForDomain(skipDomain(routineId))
                .maxByOrNull { it.timestampEpochMillis } ?: return
            db.historyEventDao().deleteById(newest.id)
        } while (load(db, now).any { it.routine.id == routineId && it.loggedSkip })
    }

    suspend fun unskip(context: Context, routineId: String) {
        val db = LifeOpsDatabase.getInstance(context)
        unskip(db, routineId)
        refreshWidgets(context, db, routineId)
    }

    /** A completion's time before and after [moveTo]. */
    data class Moved(val from: Long, val to: Long)

    /** Moves the newest completion made on [from] to [to]. Null when there is none, or nothing changes. */
    suspend fun moveDay(
        db: LifeOpsDatabase, routineId: String, from: LocalDate, to: LocalDate,
        now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault(),
    ): Moved? {
        val event = db.historyEventDao().getForDomain(routineId)
            .lastOrNull { Instant.ofEpochMilli(it.timestampEpochMillis).atZone(zone).toLocalDate() == from } ?: return null
        val moved = Moved(event.timestampEpochMillis, movedMillis(event.timestampEpochMillis, to, now, zone))
        return moved.takeIf { from != to && moveTo(db, routineId, moved.from, moved.to) }
    }

    /**
     * Changes the time of the completion made at exactly [from]: no new event, so
     * nothing is counted or done twice. False when there is no such completion,
     * which makes a repeat of the same move do nothing. A window or start date is
     * not asked about, as this corrects the record.
     */
    suspend fun moveTo(db: LifeOpsDatabase, routineId: String, from: Long, to: Long): Boolean {
        if (from == to) return false
        val events = db.historyEventDao().getForDomain(routineId)
        val event = events.firstOrNull { it.timestampEpochMillis == from } ?: return false
        db.historyEventDao().update(event.copy(timestampEpochMillis = to))
        // An ending by count keeps counting it. Not when that would also take in
        // older completions, which could remove the routine early.
        val routine = db.routineDao().getById(routineId) ?: return true
        val since = routine.endCountFrom ?: return true
        if (from >= since && to < since && events.none { it.id != event.id && it.timestampEpochMillis in to until since }) {
            db.routineDao().upsert(routine.copy(endCountFrom = to))
        }
        return true
    }

    suspend fun move(context: Context, routineId: String, from: LocalDate, to: LocalDate): Moved? {
        val db = LifeOpsDatabase.getInstance(context)
        val moved = moveDay(db, routineId, from, to) ?: return null
        movedOn(context, db, routineId)
        return moved
    }

    suspend fun moveBack(context: Context, routineId: String, moved: Moved) {
        val db = LifeOpsDatabase.getInstance(context)
        if (moveTo(db, routineId, moved.to, moved.from)) movedOn(context, db, routineId)
    }

    /** Reminders, the computer's copy and the rules catch up as after any change. */
    private suspend fun movedOn(context: Context, db: LifeOpsDatabase, routineId: String) {
        refreshWidgets(context, db, routineId)
        localTasksChanged(context)
    }

    /** What [setDay] changed, for [undoDay]. */
    data class DayChange(val added: Long? = null, val removed: List<HistoryEventEntity> = emptyList())

    /**
     * Makes [day] done or not done. Null when it already is. Ticking today asks
     * the window like any other tick; a past day is a correction, so it does not.
     * Unticking removes every completion made that day.
     */
    suspend fun setDay(
        db: LifeOpsDatabase, routineId: String, day: LocalDate, done: Boolean, gate: RoutineGate? = null,
        now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault(),
    ): DayChange? {
        val dao = db.historyEventDao()
        val onDay = dao.getForDomain(routineId)
            .filter { Instant.ofEpochMilli(it.timestampEpochMillis).atZone(zone).toLocalDate() == day }
        if (done == onDay.isNotEmpty()) return null
        if (!done) {
            onDay.forEach { dao.deleteById(it.id) }
            return DayChange(removed = onDay)
        }
        if (day == Instant.ofEpochMilli(now).atZone(zone).toLocalDate()) {
            return DayChange(added = record(db, routineId, skipped = false, atEpochMillis = now, gate = gate))
        }
        val at = movedMillis(now, day, now, zone)
        return DayChange(added = dao.insert(
            HistoryEventEntity(domain = routineId, timestampEpochMillis = at, eventType = HistoryEventEntity.EVENT_COMPLETED),
        ))
    }

    suspend fun undoDay(db: LifeOpsDatabase, change: DayChange) {
        change.added?.let { db.historyEventDao().deleteById(it) }
        change.removed.forEach { db.historyEventDao().insert(it) }
    }

    suspend fun setDay(context: Context, routineId: String, day: LocalDate, done: Boolean, gate: RoutineGate? = null): DayChange? {
        val db = LifeOpsDatabase.getInstance(context)
        val change = setDay(db, routineId, day, done, gate) ?: return null
        movedOn(context, db, routineId)
        return change
    }

    suspend fun undoDay(context: Context, routineId: String, change: DayChange) {
        val db = LifeOpsDatabase.getInstance(context)
        undoDay(db, change)
        movedOn(context, db, routineId)
    }

    suspend fun mark(context: Context, routineId: String, skipped: Boolean, gate: RoutineGate? = null): Long {
        val db = LifeOpsDatabase.getInstance(context)
        val id = record(db, routineId, skipped, gate = gate)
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
        com.lifeops.briefing.board.BoardRefresh.redraw(context)
    }
}
