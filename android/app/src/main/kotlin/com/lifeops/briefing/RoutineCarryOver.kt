package com.lifeops.briefing

import android.content.Context
import android.util.Log
import com.lifeops.briefing.data.HistoryEventEntity
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.data.doneDays
import com.lifeops.briefing.data.everyRoutine
import com.lifeops.briefing.sync.RoutineDef
import com.lifeops.briefing.sync.RoutineEdit
import com.lifeops.briefing.sync.RoutineShape
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.TaskSyncState
import com.lifeops.briefing.sync.writeAtomically
import com.lifeops.briefing.sync.dayEntries
import com.lifeops.briefing.sync.daysJson
import com.lifeops.briefing.tasks.DONE_DAY
import com.lifeops.briefing.tasks.SKIP_DAY
import com.lifeops.briefing.tasks.RoutineSettings
import com.lifeops.briefing.tasks.SCHEDULE
import com.lifeops.briefing.tasks.routine
import com.lifeops.briefing.tasks.routineTask
import com.lifeops.briefing.tasks.routineTaskId
import com.lifeops.briefing.tasks.routineTaskOf
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException

/**
 * Carries the routines of the old tables over into repeating tasks (see
 * [routineTask]), and applies what the computer says about a routine to its
 * task. The old tables are only read.
 *
 * Safe to run at any time, but where sync is set up it runs only after a pull,
 * so that a series made or deleted before a reinstall is known.
 */
internal object RoutineCarryOver {
    /** Routines that have had their series: not made again, also once deleted. Backed up with the database. */
    private const val CARRIED_PREFS = "lifeops_routines_carried"

    private fun carried(context: Context) = context.getSharedPreferences(CARRIED_PREFS, Context.MODE_PRIVATE)

    private fun pendingFile(stateFile: File) = File(stateFile.absoluteFile.parentFile, "routine-lines-pending")

    /** Noted before the sync cursor is saved, so a line is not lost before the pull is merged. */
    fun queue(stateFile: File, defs: List<RoutineDef>, edits: List<RoutineEdit>) {
        if (defs.isEmpty() && edits.isEmpty()) return
        val file = pendingFile(stateFile)
        val held = if (file.isFile) file.readLines() else emptyList()
        val lines = (held + defs.map { it.toLine() } + edits.map { it.toLine() }).distinct()
        writeAtomically(file, lines.joinToString("") { it + "\n" })
    }

    /** True when a task changed. The caller keeps a sync from running meanwhile. */
    suspend fun run(
        context: Context, db: LifeOpsDatabase, stateFile: File,
        now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault(),
    ): Boolean = RoutineRemoval.lock.withLock {
        val pass = Pass(context, db, stateFile, now, zone)
        pass.carryOver()
        pass.applyLines()
        pass.changed
    }

    private class Pass(
        val context: Context, val db: LifeOpsDatabase, val stateFile: File, val now: Instant, val zone: ZoneId,
    ) {
        var changed = false
        private val today: LocalDate = now.atZone(zone).toLocalDate()
        private val repository = OwnedTaskRepository(db)

        /** Every task id this phone or another device has ever said anything about. */
        private val logged: Set<String> by lazy {
            if (stateFile.exists()) TaskSyncState.load(stateFile).log.mapTo(mutableSetOf()) { it.id } else emptySet()
        }

        private suspend fun tasks(): List<SyncTask> = db.ownedTaskDao().getAll().map { it.toSync() }

        private suspend fun exists(routineId: String): Boolean {
            val series = routineTaskId(routineId)
            fun ofSeries(id: String) = id == series || id.startsWith("$series~")
            return tasks().any { ofSeries(it.id) || it.routine?.id == routineId } || logged.any(::ofSeries)
        }

        private fun isCarried(routineId: String) = carried(context).getBoolean(routineId, false)

        private fun note(routineId: String) {
            carried(context).edit().putBoolean(routineId, true).commit()
        }

        suspend fun carryOver() {
            for (entity in db.routineDao().everyRoutine()) {
                if (isCarried(entity.id)) continue
                try {
                    val done = db.historyEventDao().getForDomain(entity.id)
                    val skips = db.historyEventDao().getForDomain("${entity.id}_skip")
                    // Nothing of the user's yet: looked at again next time.
                    if (done.isEmpty() && skips.isEmpty() && entity in RoutineDefaults.ALL) continue
                    // A task made before this ran (a tick on a built-in) gets the old history too.
                    if (!exists(entity.id)) add(entity, done, skips) else addHistory(entity.id, done, skips)
                    note(entity.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e("RoutineCarryOver", "could not carry over '${entity.id}'", e)
                }
            }
        }

        private fun day(event: HistoryEventEntity) = Instant.ofEpochMilli(event.timestampEpochMillis).atZone(zone).toLocalDate()

        private fun taskFor(entity: RoutineEntity, done: List<HistoryEventEntity>, skips: List<HistoryEventEntity>): SyncTask {
            val endsOn = entity.endsOn?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            val left = entity.endAfter?.let { wanted ->
                wanted - done.count { it.timestampEpochMillis >= (entity.endCountFrom ?: 0) }
            }
            val over = (left != null && left <= 0) || (endsOn != null && today > endsOn)
            val doneDays = done.mapTo(mutableSetOf(), ::day)
            val made = routineTask(
                RoutineSettings(entity.id, entity.onDue, entity.anchor, entity.constraintsJson, entity.off),
                entity.title, entity.timesPerWindow, entity.perDays, doneDays,
                skips.mapTo(mutableSetOf(), ::day), endsOn, left, today, zone,
            )
            // An ended series is its last, finished, instance.
            return if (over) {
                made.copy(completed = true, completedAtEpochMillis = done.maxOfOrNull { it.timestampEpochMillis })
            } else {
                made.notAgainToday(doneDays)
            }
        }

        /** One day counts once, so one done today opens tomorrow at the earliest. */
        private fun SyncTask.notAgainToday(doneDays: Set<LocalDate>): SyncTask {
            val tomorrow = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            return if (today in doneDays && earliestStartEpochMillis < tomorrow) copy(earliestStartEpochMillis = tomorrow) else this
        }

        /** Only days the task says nothing about, so one taken back stays taken back. */
        private suspend fun addHistory(routineId: String, done: List<HistoryEventEntity>, skips: List<HistoryEventEntity>) {
            val task = routineTaskOf(tasks(), routineId) ?: return
            val held = dayEntries(task.daysJson)
            val old = skips.associate { day(it).toString() to SKIP_DAY } + done.associate { day(it).toString() to DONE_DAY }
            val merged = old + held
            if (merged == held) return
            repository.save(task.copy(daysJson = daysJson(merged)).toEntity())
            changed = true
        }

        private suspend fun add(entity: RoutineEntity, done: List<HistoryEventEntity>, skips: List<HistoryEventEntity>) {
            val made = taskFor(entity, done, skips)
            val open = if (made.completed) null else openTaskOf(entity.id)
            if (open == null) insert(made) else adopt(made, open)
            changed = true
        }

        private suspend fun insert(task: SyncTask) {
            val row = task.toEntity()
            repository.insert(if (task.noOwnWork) row else repository.withDefaultBuffer(row))
        }

        /** An unfinished task made when the routine came due (see RoutineOnDue): on this
         * phone, or in FlowSavvy and imported since. */
        private suspend fun openTaskOf(routineId: String): OwnedTaskEntity? {
            val marker = "[routine:$routineId]"
            return db.ownedTaskDao().getAll().filter { task ->
                !task.completed && task.routineJson == null && when (task.sourceProvider) {
                    "routine" -> task.sourceId == routineId
                    "flowsavvy" -> task.notes?.contains(marker) == true ||
                        runCatching { JSONObject(task.sourceJson.orEmpty()).optString("notes") }.getOrNull()?.contains(marker) == true
                    else -> false
                }
            }.minWithOrNull(compareBy({ it.earliestStartEpochMillis }, { it.id }))
        }

        /**
         * The open task becomes the series' instance, under the series' id, with what
         * was done to it. Its due time stays behind: a routine has none, and every
         * later instance would take it on.
         */
        private suspend fun adopt(made: SyncTask, open: OwnedTaskEntity) {
            val old = open.toSync()
            val task = old.copy(
                id = made.id, title = made.title, recurrenceJson = made.recurrenceJson, routineJson = made.routineJson,
                daysJson = made.daysJson, noOwnWork = made.noOwnWork,
                estimatedDurationMillis = if (made.noOwnWork) made.estimatedDurationMillis else old.estimatedDurationMillis,
                deadlineEpochMillis = null, sourceProvider = null, sourceId = null, sourceJson = null,
            )
            repository.insert(task.toEntity())
            // Whatever named the old one names this one.
            val from = JSONObject.quote(open.id)
            val to = JSONObject.quote(made.id)
            db.ownedTaskDao().getAll().forEach { other ->
                val next = other.copy(
                    dependenciesJson = other.dependenciesJson.replace(from, to),
                    partOrderJson = other.partOrderJson.replace(from, to),
                    placedAfter = if (other.placedAfter == open.id) made.id else other.placedAfter,
                )
                if (next != other) repository.save(next)
            }
            TaskDeletion.delete(context, db, open.id)
            Reminders.forget(context, "deadline:${open.id}")
        }

        suspend fun applyLines() {
            val file = pendingFile(stateFile)
            if (!file.isFile) return
            val lines = file.readLines()
            val done = File(file.parentFile, "routine-defs-applied")
            val applied = if (done.isFile) done.readLines().toSet() else emptySet()
            lines.mapNotNull(RoutineDef::parse).sortedBy { it.at }.filterNot { it.id in applied }.forEach { def ->
                take(def)
                // Noted: the same line can be fetched again, and must not bring back a routine removed since.
                done.appendText(def.id + "\n")
            }
            lines.mapNotNull(RoutineEdit::parse).sortedBy { it.at }.forEach { take(it) }
            file.delete()
        }

        /**
         * The routine's task. A built-in that has none yet gets one to change (not
         * yet saved). Null where there is no such routine, or its task was deleted.
         */
        private suspend fun target(routineId: String): SyncTask? {
            routineTaskOf(tasks(), routineId)?.let { return it }
            if (isCarried(routineId) || exists(routineId)) return null
            return RoutineDefaults.ALL.find { it.id == routineId }?.let { taskFor(it, emptyList(), emptyList()) }
        }

        private suspend fun put(task: SyncTask) {
            if (db.ownedTaskDao().getById(task.id) == null) insert(task) else repository.save(task.toEntity())
            note(task.routine!!.id)
            changed = true
        }

        private suspend fun take(def: RoutineDef) {
            val task = target(def.routine)
            val shape = def.shape
            if (task == null) {
                if (def.was != null || isCarried(def.routine) || exists(def.routine)) return
                put(
                    routineTask(
                        RoutineSettings(def.routine, shape.onDue, shape.anchor), shape.title, shape.times,
                        shape.perDays, today = today, zone = zone,
                    ),
                )
                return
            }
            val settings = task.routine!!
            val rule = Recurrence.parse(task.recurrenceJson)
            val held = RoutineShape(task.title, rule?.times ?: 1, rule?.every ?: 1, settings.anchor, settings.onDue)
            // Changed on the phone since: the phone's stands.
            if (def.was != held) return
            var next = task.copy(
                title = shape.title,
                routineJson = settings.copy(onDue = shape.onDue, anchor = shape.anchor).toJson(),
            )
            if (shape.onDue != settings.onDue) {
                val books = shape.onDue == SCHEDULE
                next = next.copy(noOwnWork = !books, estimatedDurationMillis = if (books) 3_600_000L else 60_000L)
            }
            if (shape.times != held.times || shape.perDays != held.perDays) {
                val done = task.doneDays()
                val fresh = routineTask(settings, task.title, shape.times, shape.perDays, done, today = today, zone = zone)
                    .notAgainToday(done)
                val cadence = Recurrence.parse(fresh.recurrenceJson)!!
                next = next.copy(
                    recurrenceJson = cadence.copy(until = rule?.until, count = rule?.count).toJson(),
                    earliestStartEpochMillis = if (task.completed) next.earliestStartEpochMillis else fresh.earliestStartEpochMillis,
                )
            }
            put(next)
        }

        private suspend fun take(edit: RoutineEdit) {
            val task = target(edit.routine) ?: return
            val settings = task.routine!!
            val constraints = edit.applyTo(settings.constraints) ?: return
            put(task.copy(routineJson = settings.copy(constraints = constraints).toJson()))
        }
    }
}
