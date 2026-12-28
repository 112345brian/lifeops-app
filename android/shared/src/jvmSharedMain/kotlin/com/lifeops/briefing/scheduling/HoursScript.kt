package com.lifeops.briefing.scheduling

import com.lifeops.briefing.rules.JavaScriptRuntime
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/*
 * A set of hours may have a script, `function hours(day)`, that says what each
 * date has. `day` holds date, day, month, year, weekday ("mon".."sun"), nth
 * (which one of that weekday in the month), last, and normal (the set's ranges
 * for the weekday). It returns ranges such as ["07:00-10:00"], [] or "off" for
 * none, or nothing for the normal hours.
 *
 * It gets no clock and no randomness, and runs a whole calendar month at a time,
 * so every device works out the same hours whatever it asks for first.
 */

/** Every Friday 7 to 10 as well as the normal hours, except the third. */
val EXAMPLE_HOURS_SCRIPT = """
function hours(day) {
  if (day.weekday === "fri" && day.nth !== 3) {
    return day.normal.concat("07:00-10:00");
  }
  return day.normal;
}
""".trimIndent()

const val MAX_SCRIPT_LENGTH = 10_000
private const val TIMEOUT_MILLIS = 500L
private const val RETRY_NANOS = 60_000_000_000L
private const val MAX_CACHED = 600

/** [days] holds the dates the script gave hours; any other keeps the normal ones. */
data class ScriptedMonth(val days: Map<LocalDate, List<DailyHours>>, val error: String? = null)

/** A set's script with the normal week it starts from. */
data class HoursScript(val source: String, val week: Map<DayOfWeek, List<DailyHours>> = emptyMap()) {
    /** Null keeps the normal hours. */
    fun on(date: LocalDate): List<DailyHours>? = month(YearMonth.from(date)).days[date]

    fun month(month: YearMonth): ScriptedMonth {
        val key = this to month
        cache[key]?.let { return it }
        // A script that failed as a whole is left alone for a while, not run for every month asked about.
        broken[source]?.let { (error, at) -> if (System.nanoTime() - at < RETRY_NANOS) return ScriptedMonth(emptyMap(), error) }
        return try {
            run(month).also {
                if (cache.size >= MAX_CACHED) cache.clear()
                cache[key] = it
            }
        } catch (e: InterruptedException) {
            throw e
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = short(e.message ?: e.javaClass.simpleName)
            broken[source] = error to System.nanoTime()
            ScriptedMonth(emptyMap(), error)
        }
    }

    private fun run(month: YearMonth): ScriptedMonth {
        val dates = (1..month.lengthOfMonth()).map(month::atDay)
        val input = JSONObject().put("days", JSONArray(dates.map { date ->
            JSONObject()
                .put("date", date.toString())
                .put("day", date.dayOfMonth)
                .put("month", date.monthValue)
                .put("year", date.year)
                .put("weekday", date.dayOfWeek.name.take(3).lowercase())
                .put("nth", (date.dayOfMonth - 1) / 7 + 1)
                .put("last", date.dayOfMonth + 7 > month.lengthOfMonth())
                .put("normal", JSONArray(week[date.dayOfWeek].orEmpty().sortedBy { it.start }.map { "${it.start}-${it.end}" }))
        })).toString()
        val answers = JSONObject(runBlocking { runtime.run(wrapped(source), input) }).getJSONArray("days")
        val days = mutableMapOf<LocalDate, List<DailyHours>>()
        var error: String? = null
        dates.forEachIndexed { i, date ->
            val answer = answers.getJSONObject(i)
            val problem = if (answer.has("e")) answer.getString("e") else if (!answer.has("r")) null else {
                try {
                    days[date] = read(answer.get("r"))
                    null
                } catch (e: IllegalArgumentException) {
                    e.message
                }
            }
            if (problem != null && error == null) error = short("${date.format(SHORT_DATE)}: $problem")
        }
        return ScriptedMonth(days, error)
    }

    private fun read(value: Any): List<DailyHours> {
        val text = when {
            value is String -> value
            value is JSONArray && (0 until value.length()).all { value.opt(it) is String } ->
                (0 until value.length()).joinToString(",") { value.getString(it) }
            else -> throw IllegalArgumentException("Return hours like [\"07:00-10:00\"]")
        }
        return if (text.trim().equals("off", ignoreCase = true)) emptyList() else parseRanges(text)
    }

    private companion object {
        val SHORT_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.US)
        val cache = ConcurrentHashMap<Pair<HoursScript, YearMonth>, ScriptedMonth>()
        val broken = ConcurrentHashMap<String, Pair<String, Long>>()

        /** Its own thread, so waiting for it can never starve the thread it needs. */
        val runtime = JavaScriptRuntime(
            timeoutMillis = TIMEOUT_MILLIS,
            dispatcher = Executors.newSingleThreadExecutor { task ->
                Thread(task, "hours-script").apply { isDaemon = true }
            }.asCoroutineDispatcher(),
        )

        fun short(message: String) = message.lineSequence().first().trim().take(120)

        fun wrapped(source: String) = """
const rules = (() => {
  const user = (function (Date, Math) {
$source
;return typeof hours === "function" ? hours : null;
  })(undefined, Object.create(globalThis.Math, { random: { value: undefined } }));
  return (input) => {
    if (!user) throw new Error("Define function hours(day)");
    return { days: input.days.map((day) => {
      try {
        const r = user(day);
        return r === undefined || r === null ? {} : { r };
      } catch (e) {
        return { e: String((e && e.message) || e) };
      }
    }) };
  };
})();
"""
    }
}

/** One date in the editor's preview. */
data class PreviewDay(val date: LocalDate, val ranges: List<DailyHours>)

data class HoursPreview(val days: List<PreviewDay>, val error: String? = null)

/**
 * What [set] would have on each of [length] days from [from]: a day off or a
 * change on a date first, then the script, then the normal week.
 */
fun hoursPreview(set: HourSet, daysOff: Set<LocalDate>, from: LocalDate, length: Int = 35): HoursPreview {
    val script = set.script?.takeIf { it.isNotBlank() }?.let { HoursScript(it, set.week) }
    var error: String? = null
    val days = (0 until length).map { from.plusDays(it.toLong()) }.map { date ->
        val scripted = script?.month(YearMonth.from(date))
        error = error ?: scripted?.error
        val ranges = if (date in daysOff) emptyList()
        else set.dates[date] ?: scripted?.days?.get(date) ?: set.week[date.dayOfWeek].orEmpty()
        PreviewDay(date, ranges.sortedBy { it.start })
    }
    return HoursPreview(days, error)
}
