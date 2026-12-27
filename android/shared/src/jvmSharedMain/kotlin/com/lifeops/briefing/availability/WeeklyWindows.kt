package com.lifeops.briefing.availability

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** Days of the week and a stretch of clock time on each. An end at or before the start is on the next day. */
data class Window(val days: Set<DayOfWeek>, val from: LocalTime, val to: LocalTime) {
    fun on(date: LocalDate): Span? = if (date.dayOfWeek !in days) null else {
        val end = if (to > from) date else date.plusDays(1)
        Span(date.atTime(from), end.atTime(to))
    }
}

/** Open from [start] up to and including [end]. */
data class Span(val start: LocalDateTime, val end: LocalDateTime) {
    operator fun contains(at: LocalDateTime) = at >= start && at <= end
}

/**
 * Weekly stretches of time, written "mon 18:00-07:00" or
 * "mon-fri 09:00-12:00; sat,sun 10:00-14:00". Used for routine windows and for
 * a task's scheduling hours. Days may be "daily", "weekdays", "weekends", a
 * list or a range.
 */
data class WeeklyWindows(val windows: List<Window>) {
    /** Stretches that touch [from]..[to], merged and in order. */
    fun spans(from: LocalDateTime, to: LocalDateTime): List<Span> {
        val found = mutableListOf<Span>()
        var day = from.toLocalDate().minusDays(1)
        while (!day.isAfter(to.toLocalDate())) {
            windows.forEach { window -> window.on(day)?.takeIf { it.end > from && it.start < to }?.let(found::add) }
            day = day.plusDays(1)
        }
        val merged = mutableListOf<Span>()
        for (span in found.sortedBy { it.start }) {
            val last = merged.lastOrNull()
            if (last != null && span.start <= last.end) {
                merged[merged.lastIndex] = Span(last.start, maxOf(last.end, span.end))
            } else merged += span
        }
        return merged
    }

    /** The stretch open at [at], or null. */
    fun openAt(at: LocalDateTime): Span? = spans(at.minusDays(1), at.plusSeconds(1)).firstOrNull { at in it }

    /** The first stretch still to open after [at]. */
    fun nextAfter(at: LocalDateTime): Span? = spans(at, at.plusDays(8)).firstOrNull { it.start > at }

    fun text(): String = windows.joinToString("; ") { window ->
        val days = if (window.days.size == 7) "daily" else window.days.sorted().joinToString(",") { short(it) }
        "$days ${window.from}-${window.to}"
    }

    companion object {
        fun short(day: DayOfWeek): String = day.name.take(3).lowercase()

        private fun day(name: String): DayOfWeek = DayOfWeek.entries.firstOrNull {
            name.length >= 3 && it.name.lowercase().startsWith(name)
        } ?: throw IllegalArgumentException("Not a weekday: $name")

        fun days(text: String): Set<DayOfWeek> = text.split(",").filter { it.isNotBlank() }.flatMap { part ->
            when (val word = part.trim()) {
                "daily" -> DayOfWeek.entries
                "weekdays" -> DayOfWeek.entries.take(5)
                "weekends" -> DayOfWeek.entries.drop(5)
                else -> if ('-' in word) {
                    val first = day(word.substringBefore('-'))
                    val last = day(word.substringAfter('-'))
                    generateSequence(first) { it.plus(1) }.take((last.value - first.value + 7) % 7 + 1).toList()
                } else listOf(day(word))
            }
        }.toSet()

        private val PART = Regex("""^(.+?)\s+(\d{1,2}):(\d{2})\s*-\s*(\d{1,2}):(\d{2})$""")

        /** Null for blank text; throws for anything it cannot read. */
        fun parse(text: String?): WeeklyWindows? {
            if (text.isNullOrBlank()) return null
            val windows = text.lowercase().split(";").filter { it.isNotBlank() }.map { segment ->
                val match = requireNotNull(PART.find(segment.trim())) { "Write hours like mon 18:00-07:00" }
                val (days, h1, m1, h2, m2) = match.destructured
                fun time(h: String, m: String): LocalTime {
                    require(h.toInt() in 0..23 && m.toInt() in 0..59) { "Not a time: $h:$m" }
                    return LocalTime.of(h.toInt(), m.toInt())
                }
                Window(days(days.replace(" ", "")), time(h1, m1), time(h2, m2))
                    .also { require(it.days.isNotEmpty()) { "Pick a weekday" } }
            }
            return windows.takeIf { it.isNotEmpty() }?.let(::WeeklyWindows)
        }

        /** [parse] for stored text: what cannot be read restricts nothing. */
        fun read(text: String?): WeeklyWindows? = runCatching { parse(text) }.getOrNull()
    }
}
