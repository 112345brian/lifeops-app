package com.lifeops.briefing.scheduling

import com.lifeops.briefing.availability.Span
import com.lifeops.briefing.availability.WeeklyWindows
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/*
 * Named scheduling hours ("Work", "Evenings"), kept and synced as flat
 * key/value pairs so two devices can change different things at once:
 *
 *   default                 set id
 *   list:<list name>        set id, several as "a,b", or "any"
 *   off:<date>              "1": no time at all that day
 *   set:<id>:name           blank once the set is deleted
 *   set:<id>:day:<1..7>     "09:00-12:00,13:00-17:00"
 *   set:<id>:date:<date>    a change on one date: ranges, or "off"
 *   set:<id>:script         works out each date's ranges; see HoursScript.kt
 *
 * A blank value removes what the key says. A task's hoursSpec is "@<id>",
 * several as "@<id>,@<id>", "@any", weekly text such as "mon 09:00-17:00", or
 * null to follow its list and then the default. A routine's window takes the
 * same "@<id>" form. Several sets allow the union of their hours.
 *
 * A device from before several sets reads "@a,@b" as a set it does not know,
 * so it follows the list and default, and keeps the value when it saves.
 */

const val ANY_TIME = "@any"

/** The set Settings makes for the hours a task with none of its own follows. */
const val AVAILABLE = "main"
private const val ANY = "any"
private const val OFF = "off"

data class HourSet(
    val id: String,
    val name: String,
    val week: Map<DayOfWeek, List<DailyHours>> = emptyMap(),
    val dates: Map<LocalDate, List<DailyHours>> = emptyMap(),
    /** `function hours(day)`; null uses [week] as it is. */
    val script: String? = null,
)

/** One set's hours, or one task's own weekly text. */
data class PoolHours(
    val key: String,
    val week: Map<DayOfWeek, List<DailyHours>>,
    val dates: Map<LocalDate, List<DailyHours>> = emptyMap(),
    val script: String? = null,
)

private fun HourSet.pool(off: Map<LocalDate, List<DailyHours>> = emptyMap()) =
    PoolHours("@$id", week, dates + off, script)

/** When one task may be worked on: any time in any of its [pools]. */
data class TaskWindows(val pools: List<PoolHours>) {
    private val keys = pools.mapTo(sortedSetOf()) { it.key }
    val key: String = keys.joinToString("|")

    /** Every pool of [other] is one of these, so its work has to fit in here. */
    fun contains(other: TaskWindows): Boolean = keys.containsAll(other.keys)

    operator fun plus(other: TaskWindows): TaskWindows = TaskWindows((pools + other.pools).distinctBy { it.key })

    /** Merged: an hour two pools share is there once. */
    fun spans(zone: ZoneId, from: Instant, to: Instant): List<TimeSpan> {
        if (from >= to) return emptyList()
        val found = pools.flatMap { pool ->
            val rule = pool.script?.let { HoursScript(it, pool.week) }
            schedulingWindows(SchedulingHours(zone, pool.week, pool.dates, rule?.let { it::on }), from, to)
        }
        if (pools.size < 2) return found
        val merged = mutableListOf<TimeSpan>()
        for (span in found.sortedBy { it.start }) {
            val last = merged.lastOrNull()
            if (last != null && span.start <= last.end) {
                merged[merged.lastIndex] = TimeSpan(last.start, maxOf(last.end, span.end))
            } else merged += span
        }
        return merged
    }
}

/** True for a stored value that names sets, one or several. */
fun namesSets(spec: String?): Boolean = spec != null && spec.startsWith("@") && spec != ANY_TIME

data class HourSets(
    val sets: List<HourSet> = emptyList(),
    val defaultId: String? = null,
    /** List name to set ids ("a" or "a,b"), or "any". */
    val lists: Map<String, String> = emptyMap(),
    val daysOff: Set<LocalDate> = emptySet(),
) {
    fun byId(id: String?): HourSet? = sets.firstOrNull { it.id == id }

    /** The sets there are to choose from; [AVAILABLE] is what "Default" means. */
    val pools: List<HourSet> get() = sets.filter { it.id != AVAILABLE }

    fun named(name: String): HourSet? = sets.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }

    /** The sets [value] names ("@a,@b" or a list's "a,b"); one that no longer exists is left out. */
    fun picked(value: String?): List<HourSet> = value.orEmpty().split(",")
        .mapNotNull { byId(it.trim().removePrefix("@")) }.distinctBy { it.id }

    /** Null for any time. With none of its sets left, a task follows its list and the default. */
    fun windowsFor(spec: String?, list: String?): TaskWindows? {
        if (spec == ANY_TIME) return null
        if (namesSets(spec)) {
            windows(picked(spec))?.let { return it }
        } else {
            inlineWindows(spec)?.let { return it }
        }
        val forList = list?.let(lists::get)
        if (forList == ANY) return null
        return windows(picked(forList).ifEmpty { listOfNotNull(byId(defaultId)) })
    }

    /** [spec] with [choice] (a set id) added or taken out; null and [ANY_TIME] stand alone. */
    fun toggled(spec: String?, choice: String?): String {
        if (choice == null) return ""
        if (choice == ANY_TIME) return ANY_TIME
        val ids = if (namesSets(spec)) picked(spec).map { it.id } else emptyList()
        val next = if (choice in ids) ids - choice else ids + choice
        return sets.filter { it.id in next }.joinToString(",") { "@${it.id}" }
    }

    /** A task's stored hours as the user reads them. */
    fun label(spec: String?): String = when {
        spec == null -> ""
        spec == ANY_TIME -> "Any time"
        namesSets(spec) -> picked(spec).joinToString(", ") { it.name }.ifEmpty { spec }
        else -> spec
    }

    /** What to store for typed [text]: set names separated by commas, "any", or
     * weekly hours. Throws for anything else. */
    fun spec(text: String?): String? {
        val typed = text?.trim().orEmpty()
        if (typed.isEmpty()) return null
        if (isAny(typed)) return ANY_TIME
        named(typed)?.let { return "@${it.id}" }
        val parts = typed.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (typed.startsWith("@")) return if (parts.any { it == ANY_TIME }) ANY_TIME else parts.distinct().joinToString(",")
        val found = parts.map { part -> named(part)?.let { "@${it.id}" } ?: part.takeIf { it.startsWith("@") || isAny(it) } }
        if (parts.size > 1 && null !in found) {
            return if (found.any { isAny(it!!) }) ANY_TIME else found.distinct().joinToString(",")
        }
        return WeeklyWindows.parse(typed)?.text()
    }

    private fun isAny(text: String) =
        text == ANY_TIME || text.equals(ANY, true) || text.equals("any time", true)

    private fun windows(picked: List<HourSet>): TaskWindows? =
        picked.takeIf { it.isNotEmpty() }?.let { all -> TaskWindows(all.map { it.pool() }) }
}

/** The merged stretches of [pools] on the wall clock, from a week before [at] to [days] after it. */
fun HourSets.stretches(pools: List<HourSet>, at: LocalDateTime, days: Long): List<Span> {
    // A day off has no time, the same as a set's own "off".
    val off = daysOff.associateWith { emptyList<DailyHours>() }
    val windows = TaskWindows(pools.map { it.pool(off) })
    // Starts at a midnight well back, so that a stretch keeps its real start.
    val from = at.toLocalDate().minusDays(8).atStartOfDay()
    return windows.spans(ZoneOffset.UTC, from.toInstant(ZoneOffset.UTC), at.plusDays(days).toInstant(ZoneOffset.UTC))
        .map { Span(LocalDateTime.ofInstant(it.start, ZoneOffset.UTC), LocalDateTime.ofInstant(it.end, ZoneOffset.UTC)) }
}

private fun inlineWindows(spec: String?): TaskWindows? {
    val windows = WeeklyWindows.read(spec) ?: return null
    return TaskWindows(listOf(PoolHours(windows.text(), weekOf(windows))))
}

private fun weekOf(windows: WeeklyWindows): Map<DayOfWeek, List<DailyHours>> =
    windows.windows.flatMap { window -> window.days.map { it to dailyHours(window.from, window.to) } }
        .groupBy({ it.first }, { it.second })

/** The same start and end means round the clock, short of the last minute. */
fun dailyHours(from: LocalTime, to: LocalTime) = DailyHours(from, if (from == to) from.minusMinutes(1) else to)

private val RANGE = Regex("""^(\d{1,2}):(\d{2})\s*-\s*(\d{1,2}):(\d{2})$""")

/** "9:00-12:00, 13:00-17:00"; blank is none. Throws for anything it cannot read. */
fun parseRanges(text: String): List<DailyHours> = text.split(",").map { it.trim() }.filter { it.isNotEmpty() }.map {
    val match = requireNotNull(RANGE.find(it)) { "Write hours like 09:00-12:00, 13:00-17:00" }
    val (h1, m1, h2, m2) = match.destructured
    fun time(h: String, m: String): LocalTime {
        require(h.toInt() in 0..23 && m.toInt() in 0..59) { "Not a time: $h:$m" }
        return LocalTime.of(h.toInt(), m.toInt())
    }
    dailyHours(time(h1, m1), time(h2, m2))
}

fun rangesText(ranges: List<DailyHours>): String =
    ranges.sortedBy { it.start }.joinToString(", ") { "${it.start}-${it.end}" }

/** What cannot be read is left out, not fatal. */
fun hourSets(values: Map<String, String>): HourSets {
    val names = mutableMapOf<String, String>()
    val week = mutableMapOf<String, MutableMap<DayOfWeek, List<DailyHours>>>()
    val dates = mutableMapOf<String, MutableMap<LocalDate, List<DailyHours>>>()
    val lists = mutableMapOf<String, String>()
    val scripts = mutableMapOf<String, String>()
    val daysOff = mutableSetOf<LocalDate>()
    var default: String? = null
    fun date(text: String) = runCatching { LocalDate.parse(text) }.getOrNull()
    fun ranges(text: String) = runCatching { parseRanges(text) }.getOrNull()?.takeIf { it.isNotEmpty() }
    for ((key, value) in values) {
        if (value.isBlank()) continue
        when {
            key == "default" -> default = value
            key.startsWith("list:") -> lists[key.removePrefix("list:")] = value
            key.startsWith("off:") -> date(key.removePrefix("off:"))?.let(daysOff::add)
            key.startsWith("set:") -> {
                val parts = key.split(":")
                if (parts.size < 3) continue
                val id = parts[1]
                when {
                    parts[2] == "name" -> names[id] = value
                    parts[2] == "script" && parts.size == 3 -> scripts[id] = value
                    parts[2] == "day" && parts.size == 4 -> {
                        val day = parts[3].toIntOrNull()?.takeIf { it in 1..7 } ?: continue
                        ranges(value)?.let { week.getOrPut(id) { mutableMapOf() }[DayOfWeek.of(day)] = it }
                    }
                    parts[2] == "date" && parts.size == 4 -> {
                        val on = date(parts[3]) ?: continue
                        val there = if (value == OFF) emptyList() else ranges(value) ?: continue
                        dates.getOrPut(id) { mutableMapOf() }[on] = there
                    }
                }
            }
        }
    }
    val sets = names.map { (id, name) -> HourSet(id, name, week[id].orEmpty(), dates[id].orEmpty(), scripts[id]) }
        .sortedWith(compareBy<HourSet> { it.name.lowercase() }.thenBy { it.id })
    return HourSets(sets, default, lists, daysOff)
}

/* Changes, as the keys to write. */

/** A comma separates sets where several are typed, so a name has none. */
fun nameChange(id: String, name: String) = mapOf("set:$id:name" to name.replace(",", "").trim().take(60))

fun deleteChange(id: String) = mapOf("set:$id:name" to "")

/** [text] is ranges, or blank for no hours that weekday. Throws if unreadable. */
fun dayChange(id: String, day: DayOfWeek, text: String) =
    mapOf("set:$id:day:${day.value}" to rangesText(parseRanges(text)))

/** Replaces the whole week with weekly text such as "mon-fri 09:00-17:00". Throws if unreadable. */
fun weekChange(id: String, text: String): Map<String, String> {
    val week = WeeklyWindows.parse(text)?.let(::weekOf).orEmpty()
    return DayOfWeek.entries.associate { "set:$id:day:${it.value}" to rangesText(week[it].orEmpty()) }
}

/** A change on one date: ranges, "off" or a blank to go back to the weekday's hours. */
fun dateChange(id: String, date: LocalDate, text: String?): Map<String, String> {
    val typed = text?.trim().orEmpty()
    val value = if (typed.isEmpty() || typed.equals(OFF, true)) typed.lowercase() else rangesText(parseRanges(typed))
    return mapOf("set:$id:date:$date" to value)
}

/** Blank removes the script. Throws for one too long to keep; a script that does not work is kept. */
fun scriptChange(id: String, text: String): Map<String, String> {
    val source = text.replace("\r\n", "\n").trim()
    require(source.length <= MAX_SCRIPT_LENGTH) { "Script is too long" }
    return mapOf("set:$id:script" to source)
}

fun defaultChange(id: String?) = mapOf("default" to id.orEmpty())

/** [id] is a set id or several ("@a,@b"); null or blank follows the default, [ANY_TIME] is any time. */
fun listChange(list: String, id: String?) = mapOf(
    "list:$list" to if (id == ANY_TIME) ANY else id.orEmpty().split(",").joinToString(",") { it.removePrefix("@") },
)

fun daysOffChanges(before: Set<LocalDate>, after: Set<LocalDate>): Map<String, String> =
    (before - after).associate { "off:$it" to "" } + (after - before).associate { "off:$it" to "1" }

/** Starts the default hours off, to be changed from there. */
fun availableStart(): Map<String, String> =
    nameChange(AVAILABLE, "Hours") + weekChange(AVAILABLE, "weekdays 09:00-17:00") +
        // One left from before would change the week just set.
        scriptChange(AVAILABLE, "") + defaultChange(AVAILABLE)

/** Back to any time. A set the user named stays; [AVAILABLE] goes. */
fun availableClear(id: String): Map<String, String> =
    defaultChange(null) + if (id == AVAILABLE) deleteChange(id) else emptyMap()

/** The range a "+" adds after [ranges]; null when the day has no room for one. */
fun nextRange(ranges: List<DailyHours>): DailyHours? {
    if (ranges.isEmpty()) return DailyHours(LocalTime.of(9, 0), LocalTime.of(17, 0))
    if (ranges.any { it.end < it.start }) return null
    val last = ranges.maxOf { it.end }
    return if (last.hour >= 22) null else DailyHours(last.plusHours(1), last.plusHours(2))
}

/** The stable id for weekly text moved into a set, so doing it twice makes one. */
fun migratedSetId(weekly: String): String = "m" + Integer.toHexString(weekly.hashCode())

fun migratedSetName(weekly: String): String = when (weekly) {
    WeeklyWindows.parse("weekdays 09:00-17:00")?.text() -> "Work"
    WeeklyWindows.parse("daily 18:00-22:00")?.text() -> "Evenings"
    WeeklyWindows.parse("weekends 09:00-21:00")?.text() -> "Weekends"
    else -> weekly.take(60)
}

/** These hours with the named sets and their days off counted in. */
fun WorkHours.including(sets: HourSets): WorkHours = copy(sets = sets, daysOff = daysOff + sets.daysOff)
