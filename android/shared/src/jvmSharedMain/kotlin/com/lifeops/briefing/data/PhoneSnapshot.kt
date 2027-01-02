package com.lifeops.briefing.data

import com.lifeops.briefing.scheduling.mergedSpans
import com.lifeops.briefing.scheduling.busySpans
import com.lifeops.briefing.Anchor
import com.lifeops.briefing.Routine
import com.lifeops.briefing.availability.RoutineGate
import com.lifeops.briefing.calendar.CalCalendar
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.withDue
import com.lifeops.briefing.RoutineStatus
import com.lifeops.briefing.scheduling.CalendarEvent
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.skippedOn
import com.lifeops.briefing.status
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** File name of the desktop's copy of the phone's snapshot. */
const val SNAPSHOT_FILE_NAME = "lifeops-snapshot.json"

private const val SNAPSHOT_VERSION = 1

data class SnapshotRoutine(
    val id: String,
    val title: String,
    val timesPerWindow: Int,
    val perDays: Int,
    /** "window" or "since_last", as stored in the phone's database. */
    val anchor: String,
    /** See [RoutineGate]; the effective values when a script sets them. */
    val window: String? = null,
    val notBefore: String? = null,
    /** "notify" or "schedule_task". */
    val onDue: String = "notify",
) {
    fun gate(sets: HourSets): RoutineGate = RoutineGate(window, RoutineGate.parseTime(notBefore), sets)
}

data class SnapshotEvent(val domain: String, val timestampEpochMillis: Long)

data class RoutineDay(val status: RoutineStatus, val skippedOn: LocalDate?, val doneDays: Set<LocalDate>)

/** A routine whose state the phone's rule script changed, as of the export. */
data class SnapshotRule(
    val due: Boolean,
    val skipped: Boolean,
    val label: String? = null,
    val next: String? = null,
    val priority: Int = 0,
)

/**
 * Read-only copy of what only the phone knows, for the desktop app. The phone is
 * the single writer; desktop never writes this file back. It carries no tokens
 * or keys, but it does carry task titles and money figures.
 */
data class PhoneSnapshot(
    val exportedAtEpochMillis: Long,
    val briefing: BriefingState,
    val nextTasks: NextTasksState,
    val routines: List<SnapshotRoutine>,
    val history: List<SnapshotEvent>,
    val rules: Map<String, SnapshotRule> = emptyMap(),
    /** The phone calendar's next two weeks or so; empty while it is off on the phone. */
    val calendar: List<CalendarEvent> = emptyList(),
    /** False when the phone may not read its calendar, so [calendar] says nothing. */
    val calendarOn: Boolean = true,
    /** Busy time further ahead than [calendar] goes, without saying what it is. */
    val later: List<TimeSpan> = emptyList(),
    /** The calendars the computer may add events to, by the phone's ids. */
    val calendars: List<CalCalendar> = emptyList(),
) {
    /** All the busy time known, for "is there enough time". */
    fun busyTime(): List<TimeSpan> = mergedSpans(busySpans(calendar) + later)

    private fun times(domain: String) = history.filter { it.domain == domain }.map { isoLocalDateTime(it.timestampEpochMillis) }

    fun routineStatus(routine: SnapshotRoutine, now: LocalDateTime): RoutineStatus {
        val anchor = if (routine.anchor == "since_last") Anchor.SINCE_LAST else Anchor.WINDOW
        return status(Routine(routine.id, routine.timesPerWindow, routine.perDays, anchor), times(routine.id), now)
    }

    /** What the history says about [routine] at [now], by the same rules as the phone. */
    /** Routines that can be seen at [now]. */
    fun openRoutines(now: LocalDateTime, sets: HourSets): List<SnapshotRoutine> =
        routines.filter { it.gate(sets).openAt(now) }

    fun routineDay(routine: SnapshotRoutine, now: LocalDateTime, sets: HourSets): RoutineDay {
        val gate = routine.gate(sets)
        val done = times(routine.id)
        val skips = times("${routine.id}_skip")
        // A window starts over each time it opens, as on the phone.
        val skippedOn = if (gate.windowed) {
            gate.span(now)?.let { span -> skips.filter { LocalDateTime.parse(it) >= span.start }.maxOrNull() }
                ?.let { LocalDate.parse(it.take(10)) }
        } else {
            skippedOn(routine.timesPerWindow, routine.perDays, skips, done, now)
        }
        return RoutineDay(
            status = routineStatus(routine, now).let {
                if (gate.windowed) it.withDue(!gate.answered(done, now)) else it
            },
            skippedOn = skippedOn,
            doneDays = done.map { LocalDate.parse(it.take(10)) }.toSet(),
        )
    }

    /** The briefing without reasons for routines skipped, done today or not available now. */
    fun quietBriefing(now: LocalDateTime, sets: HourSets): BriefingState {
        val quiet = routines.filter { routine ->
            !routine.gate(sets).openAt(now) ||
                routineDay(routine, now, sets).let { it.skippedOn != null || now.toLocalDate() in it.doneDays }
        }.map { it.id }.toSet()
        return briefing.copy(reasons = briefing.reasons.filterNot { it.domain in quiet })
    }

    fun toJson(): String = JSONObject().apply {
        put("version", SNAPSHOT_VERSION)
        put("exportedAt", exportedAtEpochMillis)
        put("briefing", JSONObject(briefing.toJson()))
        put("nextTasks", JSONObject(nextTasks.toJson()))
        put("routines", JSONArray(routines.map {
            JSONObject().put("id", it.id).put("title", it.title).put("times", it.timesPerWindow)
                .put("perDays", it.perDays).put("anchor", it.anchor).putOpt("window", it.window)
                .putOpt("notBefore", it.notBefore).put("onDue", it.onDue)
        }))
        put("history", JSONArray(history.map {
            JSONObject().put("domain", it.domain).put("at", it.timestampEpochMillis)
        }))
        put("calendar", JSONArray(calendar.map {
            JSONObject().put("title", it.title).put("start", it.span.start.toEpochMilli())
                .put("end", it.span.end.toEpochMilli()).put("allDay", it.allDay).put("busy", it.busy)
                .also { o -> if (it.travelBefore > 0) o.put("travelBefore", it.travelBefore) }
                .also { o -> if (it.travelAfter > 0) o.put("travelAfter", it.travelAfter) }
                .putOpt("location", it.location)
                .also { o -> if (it.tags.isNotEmpty()) o.put("tags", JSONArray(it.tags)) }
        }))
        put("calendars", JSONArray(calendars.map { JSONObject().put("id", it.id).put("name", it.name) }))
        put("calendarOn", calendarOn)
        put("later", JSONArray(later.map { JSONArray().put(it.start.toEpochMilli()).put(it.end.toEpochMilli()) }))
        put("rules", JSONObject().also { all ->
            rules.forEach { (id, r) ->
                all.put(id, JSONObject().put("due", r.due).put("skipped", r.skipped).put("label", r.label).put("next", r.next)
                    .put("priority", r.priority))
            }
        })
    }.toString()

    companion object {
        /** Throws [JSONException] for a half-synced, empty or newer-format file. */
        fun fromJson(json: String): PhoneSnapshot {
            val o = JSONObject(json)
            val version = o.getInt("version")
            if (version != SNAPSHOT_VERSION) throw JSONException("unsupported snapshot version $version")
            val routines = o.getJSONArray("routines")
            val history = o.getJSONArray("history")
            return PhoneSnapshot(
                exportedAtEpochMillis = o.getLong("exportedAt"),
                briefing = BriefingState.fromJson(o.getJSONObject("briefing").toString()),
                nextTasks = NextTasksState.fromJson(o.getJSONObject("nextTasks").toString()),
                routines = (0 until routines.length()).map { routines.getJSONObject(it) }.map {
                    SnapshotRoutine(it.getString("id"), it.getString("title"), it.getInt("times"),
                        it.getInt("perDays"), it.getString("anchor"),
                        it.optString("window").takeIf { v -> v.isNotBlank() },
                        it.optString("notBefore").takeIf { v -> v.isNotBlank() },
                        it.optString("onDue").ifBlank { "notify" })
                },
                history = (0 until history.length()).map { history.getJSONObject(it) }.map {
                    SnapshotEvent(it.getString("domain"), it.getLong("at"))
                },
                rules = o.optJSONObject("rules")?.let { all ->
                    all.keys().asSequence().associateWith { id ->
                        val r = all.getJSONObject(id)
                        SnapshotRule(r.getBoolean("due"), r.getBoolean("skipped"),
                            r.optString("label").takeIf { it.isNotEmpty() }, r.optString("next").takeIf { it.isNotEmpty() },
                            r.optInt("priority"))
                    }
                }.orEmpty(),
                later = o.optJSONArray("later")?.let { all ->
                    (0 until all.length()).map { all.getJSONArray(it) }.map {
                        TimeSpan(Instant.ofEpochMilli(it.getLong(0)), Instant.ofEpochMilli(it.getLong(1)))
                    }
                }.orEmpty(),
                calendar = o.optJSONArray("calendar")?.let { all ->
                    (0 until all.length()).map { all.getJSONObject(it) }.map {
                        CalendarEvent(
                            it.getString("title"),
                            TimeSpan(Instant.ofEpochMilli(it.getLong("start")), Instant.ofEpochMilli(it.getLong("end"))),
                            it.getBoolean("allDay"), it.getBoolean("busy"),
                            it.optInt("travelBefore"), it.optInt("travelAfter"),
                            it.optString("location").takeIf { v -> v.isNotBlank() },
                            it.optJSONArray("tags")?.let { all -> (0 until all.length()).map { i -> all.getString(i) } }.orEmpty(),
                        )
                    }
                }.orEmpty(),
                calendarOn = o.optBoolean("calendarOn", true),
                calendars = o.optJSONArray("calendars")?.let { all ->
                    (0 until all.length()).map { all.getJSONObject(it) }.map {
                        CalCalendar(it.getLong("id"), it.getString("name"), writable = true)
                    }
                }.orEmpty(),
            )
        }
    }
}

/** Epoch millis to the ISO local date-time string the routine rules parse. */
fun isoLocalDateTime(epochMillis: Long): String =
    Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDateTime().toString()

/** "Daily", "Weekly", "4\u00d7 a week": how a routine's cadence reads on screen. */
fun cadenceLabel(anchor: String, timesPerWindow: Int, perDays: Int): String {
    // Since-last routines count from the last time, so the number of times does not apply.
    val times = if (anchor == "since_last") 1 else timesPerWindow
    return when {
        times == 1 && perDays == 1 -> "Daily"
        times == 1 && perDays == 7 -> "Weekly"
        times == 1 -> "Every $perDays days"
        perDays == 7 -> "$times\u00d7 a week"
        perDays == 1 -> "$times\u00d7 a day"
        else -> "$times\u00d7 in $perDays days"
    }
}
