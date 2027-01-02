package com.lifeops.briefing.scheduling

import com.lifeops.briefing.DEFAULT_ESTIMATE_MILLIS
import com.lifeops.briefing.MAX_BUFFER_MINUTES
import com.lifeops.briefing.availability.Span
import com.lifeops.briefing.availability.WeeklyWindows
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * Named scheduling hours ("Work", "Evenings"), kept and synced as flat
 * key/value pairs so two devices can change different things at once:
 *
 *   default                 set id
 *   buffer                  minutes kept free before and after a new task
 *   list:<tag name>         set id, several as "a,b", or "any"
 *   off:<date>              "1": no time at all that day
 *   lockStarted             "1": a change leaves started time blocks in place
 *   buffer                  days before the due time that count as cutting it close
 *   max                     the most to work in a day, in minutes
 *   max:<1..7>              the same for one weekday that differs
 *   set:<id>:name           blank once the set is deleted
 *   set:<id>:day:<1..7>     "09:00-12:00,13:00-17:00"
 *   set:<id>:date:<date>    a change on one date: ranges, or "off"
 *   set:<id>:script         works out each date's ranges; see HoursScript.kt
 *   set:<id>:file           the name of the file the script came from
 *
 * A blank value removes what the key says. A task's hoursSpec is "@<id>",
 * several as "@<id>,@<id>", "@any", weekly text such as "mon 09:00-17:00", or
 * null to follow its tags and then the default. A routine's window takes the
 * same "@<id>" form. Several sets allow the union of their hours.
 *
 * A device from before several sets reads "@a,@b" as a set it does not know,
 * so it follows its tags and the default, and keeps the value when it saves.
 */

const val ANY_TIME = "@any"
private const val ANY = "any"
private const val OFF = "off"

data class HourSet(
    val id: String,
    val name: String,
    val week: Map<DayOfWeek, List<DailyHours>> = emptyMap(),
    val dates: Map<LocalDate, List<DailyHours>> = emptyMap(),
    /** `function hours(day)`; null uses [week] as it is. */
    val script: String? = null,
    /** The file [script] was picked from; null for one not picked from a file. */
    val scriptName: String? = null,
)

/** Works out what a set's script gives a date; null keeps the normal hours. */
fun interface DateRules {
    fun on(script: String, week: Map<DayOfWeek, List<DailyHours>>, date: LocalDate): List<DailyHours>?
}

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
data class TaskWindows(val pools: List<PoolHours>, private val rules: DateRules = ScriptDateRules) {
    private val keys = pools.mapTo(sortedSetOf()) { it.key }
    val key: String = keys.joinToString("|")

    /** Every pool of [other] is one of these, so its work has to fit in here. */
    fun contains(other: TaskWindows): Boolean = keys.containsAll(other.keys)

    operator fun plus(other: TaskWindows): TaskWindows = TaskWindows((pools + other.pools).distinctBy { it.key }, rules)

    /** Merged: an hour two pools share is there once. */
    fun spans(zone: ZoneId, from: Instant, to: Instant): List<TimeSpan> {
        if (from >= to) return emptyList()
        val found = pools.flatMap { pool ->
            val rule = pool.script?.let { script -> { date: LocalDate -> rules.on(script, pool.week, date) } }
            schedulingWindows(SchedulingHours(zone, pool.week, pool.dates, rule), from, to)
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
    /** Tag name to set ids ("a" or "a,b"), or "any". */
    val tags: Map<String, String> = emptyMap(),
    val daysOff: Set<LocalDate> = emptySet(),
    /** The synced daily maximum; null keeps what the device holds. */
    val maxEveryDay: Duration? = null,
    val maxByDay: Map<DayOfWeek, Duration> = emptyMap(),
    val rules: DateRules = ScriptDateRules,
    /** The estimate where the user gives none, as chosen in Settings. */
    val estimateMinutes: Long? = null,
    /** What wins when tasks compete for time. */
    val prefer: Prefer = Prefer.PRIORITY,
    /** Past and running blocks stay until Recalculate is pressed. */
    val lockStarted: Boolean = false,
    /** A task that finishes within this many days of its due time is shown as close. */
    val bufferDays: Int = DEFAULT_BUFFER_DAYS,
    /** Minutes before and after a new task, as chosen in Settings. */
    val bufferMinutes: Int = DEFAULT_BUFFER_MINUTES,
) {
    val defaultEstimate: Long get() = estimateMinutes?.let { it * 60_000 } ?: DEFAULT_ESTIMATE_MILLIS
    fun byId(id: String?): HourSet? = sets.firstOrNull { it.id == id }

    fun named(name: String): HourSet? = sets.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }

    /** The sets [value] names ("@a,@b" or a tag's "a,b"); one that no longer exists is left out. */
    fun picked(value: String?): List<HourSet> = value.orEmpty().split(",")
        .mapNotNull { byId(it.trim().removePrefix("@")) }.distinctBy { it.id }

    /** Null for any time. With none of its sets left, a task follows its tags, the first
     * added that has hours, and then the default. */
    fun windowsFor(spec: String?, tagged: List<String>): TaskWindows? {
        if (spec == ANY_TIME) return null
        if (namesSets(spec)) {
            windows(picked(spec))?.let { return it }
        } else {
            inlineWindows(spec)?.let { return it }
        }
        val forTag = tagged.firstNotNullOfOrNull { name -> tags[name]?.takeIf { it == ANY || picked(it).isNotEmpty() } }
        if (forTag == ANY) return null
        return windows(picked(forTag).ifEmpty { listOfNotNull(byId(defaultId)) })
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
        picked.takeIf { it.isNotEmpty() }?.let { all -> TaskWindows(all.map { it.pool() }, rules) }
}

/** The merged stretches of [pools] on the wall clock, from a week before [at] to [days] after it. */
fun HourSets.stretches(pools: List<HourSet>, at: LocalDateTime, days: Long): List<Span> {
    // A day off has no time, the same as a set's own "off".
    val off = daysOff.associateWith { emptyList<DailyHours>() }
    val windows = TaskWindows(pools.map { it.pool(off) }, rules)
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

/** A time as it is shown, "9 AM" or "9:30 AM". Stored hours keep the 24-hour form. */
fun clockText(time: LocalTime): String =
    time.format(DateTimeFormatter.ofPattern(if (time.minute == 0) "h a" else "h:mm a", Locale.US))

/** [rangesText] as it is shown. */
fun timesText(ranges: List<DailyHours>): String =
    ranges.sortedBy { it.start }.joinToString(", ") { "${clockText(it.start)}-${clockText(it.end)}" }

/** Ranges that overlap or touch, as one. */
fun mergedRanges(ranges: List<DailyHours>): List<DailyHours> {
    fun minutes(time: LocalTime) = time.hour * 60 + time.minute
    val found = mutableListOf<IntRange>()
    for (range in ranges.sortedBy { it.start }) {
        val from = minutes(range.start)
        // An overnight range runs into the next day.
        val to = minutes(range.end) + if (range.end < range.start) 1440 else 0
        val last = found.lastOrNull()
        when {
            last == null || from > last.last -> found += from..to
            // Longer than a day is not one range: the overnight one keeps its next morning,
            // and the one before it ends where that begins.
            maxOf(last.last, to) - last.first > 1440 -> {
                found[found.lastIndex] = last.first..from
                found += from..maxOf(last.last, to)
            }
            else -> found[found.lastIndex] = last.first..maxOf(last.last, to)
        }
    }
    return found.map {
        val start = LocalTime.ofSecondOfDay(it.first * 60L)
        if (it.last - it.first >= 1440) dailyHours(start, start)
        else dailyHours(start, LocalTime.ofSecondOfDay(it.last % 1440 * 60L))
    }
}

private fun saved(text: String) = rangesText(mergedRanges(parseRanges(text)))

/** What cannot be read is left out, not fatal. */
fun hourSets(values: Map<String, String>): HourSets {
    val names = mutableMapOf<String, String>()
    val week = mutableMapOf<String, MutableMap<DayOfWeek, List<DailyHours>>>()
    val dates = mutableMapOf<String, MutableMap<LocalDate, List<DailyHours>>>()
    val tagged = mutableMapOf<String, String>()
    val scripts = mutableMapOf<String, String>()
    val daysOff = mutableSetOf<LocalDate>()
    var default: String? = null
    var estimate: Long? = null
    var prefer = Prefer.PRIORITY
    var lockStarted = false
    var bufferDays = DEFAULT_BUFFER_DAYS
    var buffer = DEFAULT_BUFFER_MINUTES
    var maxEveryDay: Duration? = null
    val maxByDay = mutableMapOf<DayOfWeek, Duration>()
    val files = mutableMapOf<String, String>()
    fun minutes(text: String) = text.toLongOrNull()?.takeIf { it in 0..1440 }?.let(Duration::ofMinutes)
    fun date(text: String) = runCatching { LocalDate.parse(text) }.getOrNull()
    fun ranges(text: String) = runCatching { parseRanges(text) }.getOrNull()?.takeIf { it.isNotEmpty() }
    for ((key, value) in values) {
        if (value.isBlank()) continue
        when {
            key == "default" -> default = value
            key == ESTIMATE_KEY -> estimate = value.toLongOrNull()?.takeIf { it in 5..1440 }
            key == BUFFER_KEY -> buffer = value.toIntOrNull()?.takeIf { it in 0..MAX_BUFFER_MINUTES } ?: DEFAULT_BUFFER_MINUTES
            key == "max" -> maxEveryDay = minutes(value)
            key == LOCK_KEY -> lockStarted = value == "1"
            key == BUFFER_DAYS_KEY -> bufferDays = value.toIntOrNull()?.takeIf { it in 0..MAX_BUFFER_DAYS } ?: bufferDays
            key == PREFER_KEY -> prefer = Prefer.entries.firstOrNull { it.key == value } ?: prefer
            key.startsWith("max:") -> {
                val day = key.removePrefix("max:").toIntOrNull()?.takeIf { it in 1..7 } ?: continue
                minutes(value)?.let { maxByDay[DayOfWeek.of(day)] = it }
            }
            key.startsWith("list:") -> tagged[key.removePrefix("list:")] = value
            key.startsWith("off:") -> date(key.removePrefix("off:"))?.let(daysOff::add)
            key.startsWith("set:") -> {
                val parts = key.split(":")
                if (parts.size < 3) continue
                val id = parts[1]
                when {
                    parts[2] == "name" -> names[id] = value
                    parts[2] == "script" && parts.size == 3 -> scripts[id] = value
                    parts[2] == "file" && parts.size == 3 -> files[id] = value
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
    val sets = names.map { (id, name) ->
        HourSet(id, name, week[id].orEmpty(), dates[id].orEmpty(), scripts[id], files[id].takeIf { id in scripts })
    }
        .sortedWith(compareBy<HourSet> { it.name.lowercase() }.thenBy { it.id })
    return HourSets(sets, default, tagged, daysOff, maxEveryDay, maxByDay, estimateMinutes = estimate, prefer = prefer,
        lockStarted = lockStarted, bufferDays = bufferDays, bufferMinutes = buffer)
}

/* Changes, as the keys to write. */

/** A comma separates sets where several are typed, so a name has none. */
fun nameChange(id: String, name: String) = mapOf("set:$id:name" to name.replace(",", "").trim().take(60))

fun deleteChange(id: String) = mapOf("set:$id:name" to "")

/** [text] is ranges, or blank for no hours that weekday. Throws if unreadable. */
fun dayChange(id: String, day: DayOfWeek, text: String) =
    mapOf("set:$id:day:${day.value}" to saved(text))

/** Replaces the whole week with weekly text such as "mon-fri 09:00-17:00". Throws if unreadable. */
fun weekChange(id: String, text: String): Map<String, String> {
    val week = WeeklyWindows.parse(text)?.let(::weekOf).orEmpty()
    return DayOfWeek.entries.associate { "set:$id:day:${it.value}" to rangesText(mergedRanges(week[it].orEmpty())) }
}

/** A change on one date: ranges, "off" or a blank to go back to the weekday's hours. */
fun dateChange(id: String, date: LocalDate, text: String?): Map<String, String> {
    val typed = text?.trim().orEmpty()
    val value = if (typed.isEmpty() || typed.equals(OFF, true)) typed.lowercase() else saved(typed)
    return mapOf("set:$id:date:$date" to value)
}

/** Blank removes the script. Throws for one too long to keep; a script that does not work is kept. */
fun scriptChange(id: String, text: String, fileName: String = ""): Map<String, String> {
    val source = text.replace("\r\n", "\n").trim()
    require(source.length <= MAX_SCRIPT_LENGTH) { "Script is too long" }
    return mapOf("set:$id:script" to source, "set:$id:file" to if (source.isEmpty()) "" else fileName.trim().take(100))
}

/** The most bytes worth reading from a picked file: more cannot fit [MAX_SCRIPT_LENGTH]. */
const val MAX_SCRIPT_BYTES = MAX_SCRIPT_LENGTH * 4

/** At most one byte over [MAX_SCRIPT_BYTES], so that a large file is seen to be large and not read through. */
fun InputStream.readScript(): ByteArray {
    val buffer = ByteArray(MAX_SCRIPT_BYTES + 1)
    var size = 0
    while (size < buffer.size) {
        val read = read(buffer, size, buffer.size - size)
        if (read < 0) break
        size += read
    }
    return buffer.copyOf(size)
}

/** The script file a person picked, as the keys to write. Throws with a short message for one that cannot be kept. */
fun pickedScript(id: String, fileName: String, bytes: ByteArray): Map<String, String> {
    require(bytes.size <= MAX_SCRIPT_BYTES) { "Script is too long" }
    val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
    val text = runCatching { decoder.decode(ByteBuffer.wrap(bytes)).toString() }.getOrNull()?.removePrefix("\uFEFF")
    require(text != null && '\u0000' !in text) { "Not a text file" }
    require(text.isNotBlank()) { "Empty file" }
    return scriptChange(id, text, fileName.ifBlank { "script.js" })
}

fun defaultChange(id: String?) = mapOf("default" to id.orEmpty())
const val ESTIMATE_KEY = "estimate"
fun estimateChange(minutes: Long) = mapOf(ESTIMATE_KEY to "$minutes")
const val PREFER_KEY = "prefer"
fun preferChange(prefer: Prefer) = mapOf(PREFER_KEY to prefer.key)
const val LOCK_KEY = "lockStarted"
fun lockChange(on: Boolean) = mapOf(LOCK_KEY to if (on) "1" else "")
const val BUFFER_DAYS_KEY = "bufferDays"
const val DEFAULT_BUFFER_DAYS = 1
const val MAX_BUFFER_DAYS = 30
/** Kept free on each side of a new task until another length is set. */
const val DEFAULT_BUFFER_MINUTES = 5
fun bufferDaysChange(days: Int) = mapOf(BUFFER_DAYS_KEY to "${days.coerceIn(0, MAX_BUFFER_DAYS)}")
const val BUFFER_KEY = "buffer"
fun bufferChange(minutes: Int) = mapOf(BUFFER_KEY to "$minutes")

/** [id] is a set id or several ("@a,@b"); null or blank follows the default, [ANY_TIME] is any time. */
fun tagHoursChange(tag: String, id: String?) = mapOf(
    "list:$tag" to if (id == ANY_TIME) ANY else id.orEmpty().split(",").joinToString(",") { it.removePrefix("@") },
)

fun daysOffChanges(before: Set<LocalDate>, after: Set<LocalDate>): Map<String, String> =
    (before - after).associate { "off:$it" to "" } + (after - before).associate { "off:$it" to "1" }

/** A new set, starting at Monday to Friday, 9 to 5. */
fun newSetChange(id: String, name: String): Map<String, String> =
    nameChange(id, name) + weekChange(id, "weekdays 09:00-17:00")

/** Why [name] cannot name a set, or null. [own] is the set being renamed. */
fun HourSets.nameProblem(name: String, own: String? = null): String? {
    val typed = name.replace(",", "").trim()
    return when {
        typed.isEmpty() -> "Name it"
        typed.startsWith("@") || typed.lowercase() in setOf("any", "any time", "default") -> "Name is reserved"
        sets.any { it.id != own && it.name.equals(typed, ignoreCase = true) } -> "Name is taken"
        else -> null
    }
}

/** One time on each weekday of [days]. */
fun daysChange(id: String, days: Set<DayOfWeek>, ranges: List<DailyHours>): Map<String, String> =
    days.fold(emptyMap()) { all, day -> all + dayChange(id, day, rangesText(ranges)) }

/** The daily maximum as synced keys. */
fun maxChanges(hours: WorkHours): Map<String, String> =
    mapOf("max" to hours.perDay.toMinutes().toString()) +
        DayOfWeek.entries.associate { "max:${it.value}" to (hours.weekly[it]?.toMinutes()?.toString() ?: "") }

/**
 * What a device that kept the daily maximum to itself writes, once: nothing when
 * [values] already has one, or when the device never changed its own.
 */
fun maxSeed(values: Map<String, String>, local: WorkHours): Map<String, String> =
    if (!values["max"].isNullOrBlank() || (local.perDay == DEFAULT_MAX && local.weekly.isEmpty())) emptyMap()
    else maxChanges(local).filterValues { it.isNotEmpty() }

val DEFAULT_MAX: Duration = Duration.ofHours(3)

/** What names [id]: "Default", tag names, then the given tasks and routines whose stored hours do. */
fun HourSets.uses(
    id: String, tasks: List<Pair<String, String?>> = emptyList(), routines: List<Pair<String, String?>> = emptyList(),
): List<String> {
    fun names(value: String?) = value != null && value.split(",").any { it.trim().removePrefix("@") == id }
    return listOfNotNull("Default".takeIf { defaultId == id }) +
        tags.filterValues(::names).keys.sorted().map { "#$it" } +
        (tasks + routines).filter { namesSets(it.second) && names(it.second) }.map { it.first }
}

private val SHORT_DAYS = mapOf(
    DayOfWeek.MONDAY to "Mon", DayOfWeek.TUESDAY to "Tue", DayOfWeek.WEDNESDAY to "Wed",
    DayOfWeek.THURSDAY to "Thu", DayOfWeek.FRIDAY to "Fri", DayOfWeek.SATURDAY to "Sat", DayOfWeek.SUNDAY to "Sun",
)

/** One line on a set: "Mon-Fri 09:00-17:00 · Sat 10:00-12:00 · gym.js". */
fun HourSet.summary(): String {
    val runs = mutableListOf<Pair<MutableList<DayOfWeek>, String>>()
    for (day in DayOfWeek.entries) {
        val times = timesText(week[day].orEmpty())
        val last = runs.lastOrNull()
        if (last != null && last.second == times && last.first.last().value == day.value - 1) last.first += day
        else runs += mutableListOf(day) to times
    }
    val parts = runs.filter { it.second.isNotEmpty() }.map { (days, times) ->
        val span = if (days.size == 1) SHORT_DAYS[days[0]]
            else "${SHORT_DAYS[days.first()]}-${SHORT_DAYS[days.last()]}"
        "$span $times"
    }
    val script = script?.takeIf { it.isNotBlank() }?.let { scriptName ?: "Script" }
    return (parts + listOfNotNull(script)).joinToString(" · ").ifEmpty { "No hours" }
}

/** One line for Settings: the default hours and the daily maximum. */
fun WorkHours.summary(): String {
    val max = DayOfWeek.entries.map { weekly[it] ?: perDay }
    val usual = max.groupingBy { it }.eachCount().maxBy { it.value }.key
    val others = DayOfWeek.entries.filter { max[it.value - 1] != usual }
        .joinToString("") { ", ${SHORT_DAYS[it]} ${max[it.value - 1].words()}" }
    return "${sets.byId(sets.defaultId)?.summary() ?: "Any time"} · max ${usual.words()}$others"
}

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

/** These hours with the named sets, their days off and the synced daily maximum counted in. */
fun WorkHours.including(sets: HourSets): WorkHours = copy(
    perDay = sets.maxEveryDay ?: perDay,
    weekly = if (sets.maxEveryDay != null) sets.maxByDay else weekly,
    sets = sets,
    daysOff = daysOff + sets.daysOff,
)
