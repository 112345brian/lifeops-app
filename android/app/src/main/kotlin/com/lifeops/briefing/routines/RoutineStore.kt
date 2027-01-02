package com.lifeops.briefing.routines

import androidx.sqlite.db.SupportSQLiteDatabase
import com.lifeops.briefing.data.HistoryEventEntity
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.data.nextInstanceId
import com.lifeops.briefing.data.previousInstanceId
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.daysJson
import com.lifeops.briefing.sync.dayEntries
import com.lifeops.briefing.tasks.DONE_DAY
import com.lifeops.briefing.tasks.RoutineSettings
import com.lifeops.briefing.tasks.SCHEDULE
import com.lifeops.briefing.tasks.SKIP_DAY
import com.lifeops.briefing.tasks.marked
import com.lifeops.briefing.tasks.routine
import com.lifeops.briefing.tasks.routineTask
import com.lifeops.briefing.tasks.routineTasks
import com.lifeops.briefing.toEntity
import com.lifeops.briefing.toSync
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/*
 * Routines as this phone reads and writes them: repeating tasks (see
 * shared's RoutineTasks.kt). RoutineEntity is only the shape screens and
 * engines are handed; nothing here reads or writes the old routines table.
 * A built-in with no task yet is its default, and gets a task once something
 * is recorded on it or changed.
 */

/* A new install starts with the built-ins switched off. There is no task to say
 * so, and a pushed one could override another device's, so it is a marker. */
private const val OFF_MARKER = "routine_builtins_off"

fun startBuiltInsOff(db: SupportSQLiteDatabase) {
    db.execSQL("CREATE TABLE IF NOT EXISTS $OFF_MARKER (unused INTEGER)")
}

internal fun LifeOpsDatabase.builtInsStartOff(): Boolean = openHelper.writableDatabase
    .query("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = '$OFF_MARKER'").use { it.moveToFirst() }

/* ---- reading ---- */

private fun view(task: SyncTask): RoutineEntity {
    val settings = task.routine!!
    val rule = Recurrence.parse(task.recurrenceJson)
    val days = when (rule?.unit) {
        null -> 7
        Recurrence.Unit.DAY -> rule!!.every
        Recurrence.Unit.WEEK -> rule!!.every * 7
        Recurrence.Unit.MONTH -> rule!!.every * 30
        Recurrence.Unit.YEAR -> rule!!.every * 365
    }
    return RoutineEntity(
        id = settings.id, title = task.title, timesPerWindow = rule?.times ?: 1, perDays = days,
        /* As stored: one that cannot be read is left alone by what reads it, not guessed at. */
        anchor = settings.anchor,
        onDue = settings.onDue, constraintsJson = settings.constraints,
        endsOn = rule?.until?.toString(),
        /* The completions still wanted, not a total. */
        endAfter = rule?.count, off = settings.off,
    )
}

private fun routinesFrom(tasks: List<SyncTask>, builtInsOff: Boolean): List<RoutineEntity> {
    val saved = routineTasks(tasks).map(::view)
    val defaults = RoutineDefaults.ALL.filter { d -> saved.none { it.id == d.id } }.map { it.copy(off = builtInsOff) }
    return (saved + defaults).sortedBy { it.id }
}

private suspend fun LifeOpsDatabase.syncTasks(): List<SyncTask> = ownedTaskDao().getAll().map { it.toSync() }

/** Every routine, off ones included. */
suspend fun LifeOpsDatabase.routines(): List<RoutineEntity> = routinesFrom(syncTasks(), builtInsStartOff())

/** The routines that are on. Whatever acts on or shows routines starts here. */
suspend fun LifeOpsDatabase.liveRoutines(): List<RoutineEntity> = routines().filterNot { it.off }

suspend fun LifeOpsDatabase.routine(id: String): RoutineEntity? = routines().find { it.id == id }

suspend fun LifeOpsDatabase.offRoutineIds(): Set<String> = routines().filter { it.off }.map { it.id }.toSet()

suspend fun LifeOpsDatabase.isRoutineOff(id: String): Boolean = routine(id)?.off == true

fun LifeOpsDatabase.observeRoutines(): Flow<List<RoutineEntity>> = ownedTaskDao().observeAll()
    .map { rows -> routinesFrom(rows.map { it.toSync() }, builtInsStartOff()) }
    .distinctUntilChanged()
    .flowOn(Dispatchers.IO)

/** Every instance of a routine's series, finished ones included. */
internal suspend fun LifeOpsDatabase.routineSeries(id: String): List<SyncTask> =
    syncTasks().filter { it.routine?.id == id }

/** The instance that speaks for the routine: its open one, or its last. */
internal suspend fun LifeOpsDatabase.currentRoutineTask(id: String): SyncTask? =
    routineTasks(routineSeries(id)).firstOrNull()

internal fun dayOf(millis: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate =
    Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

private fun iso(millis: Long): String =
    LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault()).toString()

private const val SERIES = "routine:"

private fun removedSeries(tasks: List<SyncTask>): Map<String, List<SyncTask>> {
    val live = tasks.mapNotNullTo(mutableSetOf()) { it.routine?.id }
    return tasks.filter { it.routine == null && it.completed && it.id.startsWith(SERIES) }
        .groupBy { it.id.removePrefix(SERIES).substringBefore('~') }
        .filterKeys { it !in live }
}

/** The days marked [mark] on the instance that speaks for the series. */
private fun markedDays(series: List<SyncTask>, mark: String): List<LocalDate> {
    val task = routineTasks(series).firstOrNull() ?: series.maxByOrNull { instanceNumber(it.id) } ?: return emptyList()
    return dayEntries(task.daysJson).filterValues { it == mark }.keys
        .mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }.sorted()
}

/** One time per done day: when it was finished, or the day's start where no instance says. */
private fun doneMillis(series: List<SyncTask>): List<Long> {
    val zone = ZoneId.systemDefault()
    val finished = series.mapNotNull { it.completedAtEpochMillis?.takeIf { _ -> it.completed } }
        .groupBy { dayOf(it) }
    return markedDays(series, DONE_DAY).map { day ->
        finished[day]?.max() ?: day.atStartOfDay(zone).toInstant().toEpochMilli()
    }
}

/** A skip is a day; it counts as made at the end of it, so it answers that day's window. */
private fun skipMillis(series: List<SyncTask>): List<Long> = markedDays(series, SKIP_DAY).map {
    it.atTime(23, 59).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
}

suspend fun LifeOpsDatabase.routineDoneTimes(id: String): List<String> = doneMillis(routineSeries(id)).map(::iso)

suspend fun LifeOpsDatabase.routineSkipTimes(id: String): List<String> = skipMillis(routineSeries(id)).map(::iso)

suspend fun LifeOpsDatabase.routineLastDone(id: String): Long? = doneMillis(routineSeries(id)).maxOrNull()

/**
 * Everything that happened, for history, reports and rule scripts: routines from
 * their tasks, and every other domain from the history table. Made-up rows have
 * negative ids.
 */
suspend fun LifeOpsDatabase.allHistory(): List<HistoryEventEntity> {
    val tasks = syncTasks()
    // A removed routine's finished tasks are still its history.
    val all = tasks.filter { it.routine != null }.groupBy { it.routine!!.id } + removedSeries(tasks)
    val ids = routinesFrom(tasks, false).map { it.id }.toSet() + all.keys
    val other = historyEventDao().getAll().filterNot { it.domain.removeSuffix("_skip") in ids }
    var next = -1L
    val mine = all.flatMap { (id, series) ->
        doneMillis(series).map { HistoryEventEntity(next--, id, it, HistoryEventEntity.EVENT_COMPLETED) } +
            skipMillis(series).map { HistoryEventEntity(next--, "${id}_skip", it, HistoryEventEntity.EVENT_SKIPPED) }
    }
    return other + mine
}

/* ---- writing ---- */

private fun instanceNumber(id: String) = if (previousInstanceId(id) == null) 0 else id.substringAfterLast('~').toInt()

private suspend fun LifeOpsDatabase.put(task: SyncTask) {
    OwnedTaskRepository(this).save(task.toEntity())
}

private suspend fun LifeOpsDatabase.add(task: SyncTask) {
    val repository = OwnedTaskRepository(this)
    var entity = task.toEntity().copy(createdAtEpochMillis = System.currentTimeMillis())
    if (task.routine?.onDue == SCHEDULE) entity = repository.withDefaultBuffer(entity)
    repository.insert(entity)
}

/** An open instance opens when its done days say a completion is owed again. */
private suspend fun LifeOpsDatabase.reopenDay(id: String, today: LocalDate = LocalDate.now()) {
    val series = routineSeries(id)
    val open = routineTasks(series).firstOrNull()?.takeIf { !it.completed } ?: return
    val rule = Recurrence.parse(open.recurrenceJson) ?: return
    if (rule.unit != Recurrence.Unit.DAY) return
    val recent = markedDays(series, DONE_DAY).filter { it > today.minusDays(rule.every.toLong()) }
    val opens = if (recent.size < rule.times) today else recent[recent.size - rule.times].plusDays(rule.every.toLong())
    val millis = opens.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    if (millis != open.earliestStartEpochMillis) put(open.copy(earliestStartEpochMillis = millis))
}

/** The routine's task, made from its default where a built-in has none yet. */
internal suspend fun LifeOpsDatabase.ensureRoutineTask(id: String, today: LocalDate = LocalDate.now()): SyncTask? {
    currentRoutineTask(id)?.let { return it }
    val default = RoutineDefaults.ALL.find { it.id == id } ?: return null
    add(taskFor(default.copy(off = builtInsStartOff()), today))
    return currentRoutineTask(id)
}

private fun settingsOf(routine: RoutineEntity) = RoutineSettings(
    routine.id, routine.onDue, routine.anchor, routine.constraintsJson, routine.off,
)

private fun taskFor(routine: RoutineEntity, today: LocalDate) = routineTask(
    settingsOf(routine), routine.title, routine.timesPerWindow, routine.perDays,
    endsOn = routine.endsOn?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
    endAfter = routine.endAfter, today = today,
)

/** Adds a routine, or changes the one with its id. */
suspend fun LifeOpsDatabase.saveRoutine(routine: RoutineEntity, today: LocalDate = LocalDate.now()) {
    val current = currentRoutineTask(routine.id)
    val made = taskFor(routine, today)
    if (current == null) {
        add(made)
        return
    }
    val was = view(current)
    val sameCadence = was.timesPerWindow == routine.timesPerWindow && was.perDays == routine.perDays &&
        was.endsOn == routine.endsOn && was.endAfter == routine.endAfter
    var changed = current.copy(
        title = made.title,
        /* A repeat set on the Tasks screen is kept while the form's figures are unchanged. */
        recurrenceJson = if (sameCadence) current.recurrenceJson else made.recurrenceJson,
        routineJson = made.routineJson,
    )
    if (was.onDue != routine.onDue) {
        changed = changed.copy(estimatedDurationMillis = made.estimatedDurationMillis, noOwnWork = made.noOwnWork)
    }
    if (current.completed && !sameCadence) {
        /* The series had ended; the new figures start it again. */
        add(changed.copy(
            id = nextInstanceId(current.id), completed = false, completedAtEpochMillis = null,
            completedDurationMillis = 0, spentJson = "{}", sourceJson = null,
            earliestStartEpochMillis = made.earliestStartEpochMillis,
        ))
        return
    }
    put(changed)
    if (!sameCadence) reopenDay(routine.id, today)
}

/** Switches a routine; its history and settings stay. */
internal suspend fun LifeOpsDatabase.setRoutineOff(id: String, off: Boolean) {
    val series = routineSeries(id)
    if (series.isEmpty()) {
        val default = RoutineDefaults.ALL.find { it.id == id } ?: return
        if (off != builtInsStartOff()) add(taskFor(default.copy(off = off), LocalDate.now()))
        return
    }
    series.forEach { task ->
        val settings = task.routine!!
        if (settings.off != off) put(task.copy(routineJson = settings.copy(off = off).toJson()))
    }
}

/**
 * Open instances go. Finished ones stay as finished tasks, which keeps the
 * history: the last of them takes the days noted since. With none finished, as
 * after carrying an old routine over, the open one stays as finished instead.
 */
internal suspend fun LifeOpsDatabase.dropRoutine(id: String) {
    val series = routineSeries(id)
    val days = routineTasks(series).firstOrNull()?.daysJson ?: return
    val done = markedDays(series, DONE_DAY)
    val finished = series.filter { it.completed }.sortedBy { instanceNumber(it.id) }
    val open = series.filterNot { it.completed }
    finished.forEach {
        put(it.copy(routineJson = null, daysJson = if (it === finished.last()) days else it.daysJson))
    }
    val kept = open.maxByOrNull { instanceNumber(it.id) }?.takeIf { finished.isEmpty() && done.isNotEmpty() }
    kept?.let {
        val last = done.last().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        put(it.copy(completed = true, completedAtEpochMillis = last, routineJson = null, recurrenceJson = null))
    }
    open.filter { it !== kept }.forEach { OwnedTaskRepository(this).delete(it.id) }
}

/**
 * Records a completion at [at]. False when that day is already done. The open
 * instance is finished, which makes the next; an older day is only marked.
 */
internal suspend fun LifeOpsDatabase.tickRoutine(id: String, at: Long): Boolean {
    val day = dayOf(at)
    ensureRoutineTask(id, day) ?: return false
    val series = routineSeries(id)
    val current = routineTasks(series).first()
    val done = markedDays(series, DONE_DAY)
    if (day in done) return false
    if (current.completed || done.any { it > day }) {
        put(current.marked(day, DONE_DAY))
        reopenDay(id)
        return true
    }
    /* A routine can be done early, which a task otherwise refuses. */
    if (current.earliestStartEpochMillis > at) put(current.copy(earliestStartEpochMillis = at))
    OwnedTaskRepository(this).setCompleted(current.id, true, at)
    /* A repeat changed on the Tasks screen may not note the day itself. */
    currentRoutineTask(id)?.takeIf { day !in markedDays(listOf(it), DONE_DAY) }?.let { put(it.marked(day, DONE_DAY)) }
    return true
}

/** Whether a routine's open task takes planned time itself, or something else books it. */
internal suspend fun LifeOpsDatabase.bookRoutine(id: String, here: Boolean) {
    val open = currentRoutineTask(id)?.takeIf { !it.completed } ?: return
    if (open.noOwnWork == here) put(open.copy(noOwnWork = !here))
}

/** Marks [day] skipped. False when it is already done or skipped. */
internal suspend fun LifeOpsDatabase.skipRoutine(id: String, day: LocalDate): Boolean {
    val current = ensureRoutineTask(id, day) ?: return false
    if (dayEntries(current.daysJson)[day.toString()].let { it == DONE_DAY || it == SKIP_DAY }) return false
    put(current.marked(day, SKIP_DAY))
    return true
}

internal suspend fun LifeOpsDatabase.unskipRoutineDay(id: String, day: LocalDate) {
    routineSeries(id).filter { dayEntries(it.daysJson)[day.toString()] == SKIP_DAY }.forEach { put(it.marked(day, "")) }
}

/** Takes back [day]'s completion, leaving one open instance. */
internal suspend fun LifeOpsDatabase.untickRoutine(id: String, day: LocalDate) {
    val repository = OwnedTaskRepository(this)
    routineSeries(id).filter { it.completed }.maxByOrNull { instanceNumber(it.id) }
        ?.takeIf { last -> last.completedAtEpochMillis?.let { dayOf(it) } == day }
        ?.let { repository.setCompleted(it.id, false) }
    routineSeries(id).filter { dayEntries(it.daysJson)[day.toString()] == DONE_DAY }.forEach { put(it.marked(day, "")) }
    /* A next instance that was changed since is not removed with the undo. */
    val open = routineSeries(id).filter { !it.completed }.sortedBy { instanceNumber(it.id) }
    if (open.size > 1) {
        var kept = open.first()
        open.drop(1).filter { it.spentDurationMillis == 0L }.forEach { later ->
            val days = dayEntries(later.daysJson) + (day.toString() to "")
            kept = kept.copy(
                title = later.title, routineJson = later.routineJson,
                daysJson = daysJson(dayEntries(kept.daysJson) + days),
            )
            repository.delete(later.id)
        }
        put(kept)
    }
    reopenDay(id)
}

/**
 * Moves the completion made at [from] to [to]. False when there is none, so a
 * repeat does nothing, and when the other day is already done.
 */
internal suspend fun LifeOpsDatabase.moveRoutineDone(id: String, from: Long, to: Long): Boolean {
    if (from == to) return false
    val series = routineSeries(id)
    val done = markedDays(series, DONE_DAY)
    val fromDay = dayOf(from)
    val toDay = dayOf(to)
    val instance = series.firstOrNull { it.completed && it.completedAtEpochMillis == from }
    if (fromDay !in done) return false
    if (fromDay != toDay && toDay in done) return false
    if (instance == null) {
        val timed = series.any { it.completed && it.completedAtEpochMillis?.let { at -> dayOf(at) } == fromDay }
        if (timed || fromDay == toDay) return false
    } else {
        put(instance.copy(completedAtEpochMillis = to))
    }
    if (fromDay != toDay) {
        routineSeries(id).filter { dayEntries(it.daysJson)[fromDay.toString()] == DONE_DAY }
            .forEach { put(it.marked(fromDay, "").marked(toDay, DONE_DAY)) }
        reopenDay(id)
    }
    return true
}
