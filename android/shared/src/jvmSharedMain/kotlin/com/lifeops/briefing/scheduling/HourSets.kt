package com.lifeops.briefing.scheduling

import com.lifeops.briefing.availability.WeeklyWindows
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/*
 * Named scheduling hours ("Work", "Evenings"), kept and synced as flat
 * key/value pairs so two devices can change different things at once:
 *
 *   default                 set id
 *   list:<list name>        set id, or "any"
 *   off:<date>              "1": no time at all that day
 *   set:<id>:name           blank once the set is deleted
 *   set:<id>:day:<1..7>     "09:00-12:00,13:00-17:00"
 *   set:<id>:date:<date>    a change on one date: ranges, or "off"
 *
 * A blank value removes what the key says. A task's hoursSpec is "@<id>",
 * "@any", weekly text such as "mon 09:00-17:00", or null to follow its list
 * and then the default.
 */

const val ANY_TIME = "@any"
private const val ANY = "any"
private const val OFF = "off"

data class HourSet(
    val id: String,
    val name: String,
    val week: Map<DayOfWeek, List<DailyHours>> = emptyMap(),
    val dates: Map<LocalDate, List<DailyHours>> = emptyMap(),
)

/** When one task may be worked on. Equal [key]s share the same time. */
data class TaskWindows(
    val key: String,
    val week: Map<DayOfWeek, List<DailyHours>>,
    val dates: Map<LocalDate, List<DailyHours>> = emptyMap(),
) {
    fun spans(zone: ZoneId, from: Instant, to: Instant): List<TimeSpan> =
        if (from < to) schedulingWindows(SchedulingHours(zone, week, dates), from, to) else emptyList()
}

data class HourSets(
    val sets: List<HourSet> = emptyList(),
    val defaultId: String? = null,
    /** List name to set id, or "any". */
    val lists: Map<String, String> = emptyMap(),
    val daysOff: Set<LocalDate> = emptySet(),
) {
    fun byId(id: String?): HourSet? = sets.firstOrNull { it.id == id }

    fun named(name: String): HourSet? = sets.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }

    /** Null for any time. A set that no longer exists falls back to the list's and default. */
    fun windowsFor(spec: String?, list: String?): TaskWindows? {
        if (spec == ANY_TIME) return null
        if (spec != null && spec.startsWith("@")) {
            byId(spec.drop(1))?.let { return it.windows() }
        } else {
            inlineWindows(spec)?.let { return it }
        }
        val forList = list?.let(lists::get)
        if (forList == ANY) return null
        return (byId(forList) ?: byId(defaultId))?.windows()
    }

    /** A task's stored hours as the user reads them. */
    fun label(spec: String?): String = when {
        spec == null -> ""
        spec == ANY_TIME -> "Any time"
        spec.startsWith("@") -> byId(spec.drop(1))?.name ?: spec
        else -> spec
    }

    /** What to store for typed [text]: a set name, "any", or weekly hours. Throws for anything else. */
    fun spec(text: String?): String? {
        val typed = text?.trim().orEmpty()
        if (typed.isEmpty()) return null
        if (typed.equals(ANY, true) || typed.equals("any time", true)) return ANY_TIME
        named(typed)?.let { return "@${it.id}" }
        if (typed.startsWith("@")) return typed
        return WeeklyWindows.parse(typed)?.text()
    }
}

private fun HourSet.windows() = TaskWindows("@$id", week, dates)

private fun inlineWindows(spec: String?): TaskWindows? {
    val windows = WeeklyWindows.read(spec) ?: return null
    return TaskWindows(windows.text(), weekOf(windows))
}

private fun weekOf(windows: WeeklyWindows): Map<DayOfWeek, List<DailyHours>> =
    windows.windows.flatMap { window -> window.days.map { it to dailyHours(window.from, window.to) } }
        .groupBy({ it.first }, { it.second })

/** The same start and end means round the clock, short of the last minute. */
private fun dailyHours(from: LocalTime, to: LocalTime) = DailyHours(from, if (from == to) from.minusMinutes(1) else to)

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
    val sets = names.map { (id, name) -> HourSet(id, name, week[id].orEmpty(), dates[id].orEmpty()) }
        .sortedWith(compareBy<HourSet> { it.name.lowercase() }.thenBy { it.id })
    return HourSets(sets, default, lists, daysOff)
}

/* Changes, as the keys to write. */

fun nameChange(id: String, name: String) = mapOf("set:$id:name" to name.trim().take(60))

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

fun defaultChange(id: String?) = mapOf("default" to id.orEmpty())

/** [id] null follows the default; [ANY_TIME] is any time. */
fun listChange(list: String, id: String?) = mapOf("list:$list" to if (id == ANY_TIME) ANY else id.orEmpty())

fun daysOffChanges(before: Set<LocalDate>, after: Set<LocalDate>): Map<String, String> =
    (before - after).associate { "off:$it" to "" } + (after - before).associate { "off:$it" to "1" }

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
