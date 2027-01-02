package com.lifeops.desktop

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/* The one way a date is written on screen, as the lists write it. */

private val DAY = DateTimeFormatter.ofPattern("MMM d", Locale.US)
private val DAY_YEAR = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)
internal val CLOCK_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

/** "Jan 3", with the year only when it is not that of [today]. */
internal fun dayLabel(day: LocalDate, today: LocalDate): String =
    day.format(if (day.year == today.year) DAY else DAY_YEAR)

/** "Jan 3, 10:00 AM". */
internal fun stampLabel(at: LocalDateTime, today: LocalDate): String =
    dayLabel(at.toLocalDate(), today) + ", " + at.format(CLOCK_TIME)

private val SHOWN = Regex("""([a-z]{3,9}) +(\d{1,2})(?:,? +(\d{4}))?(?:,? +(\d{1,2})(?::(\d{2}))? *([ap])m)?""", RegexOption.IGNORE_CASE)
private val MONTHS = java.time.Month.values().map { it.name.lowercase() }

/**
 * [text] as [dayLabel] or [stampLabel] writes it: the day, and the time when there is one. No year
 * means that of [today]. Null for other text, a day with neither year nor time included, which is
 * left to the reader of words to place. Throws IllegalArgumentException for a day that is not one.
 */
internal fun readShown(text: String, today: LocalDate): Pair<LocalDate, java.time.LocalTime?>? {
    val found = SHOWN.matchEntire(text.trim()) ?: return null
    val (name, day, year, hour, minute, half) = found.destructured
    val month = MONTHS.indexOfFirst { it == name.lowercase() || it.take(3) == name.lowercase() } + 1
    if (month == 0 || (year.isEmpty() && hour.isEmpty())) return null
    return try {
        val date = LocalDate.of(year.ifEmpty { today.year.toString() }.toInt(), month, day.toInt())
        val time = if (hour.isEmpty()) null else {
            require(hour.toInt() in 1..12) { "No such time: $text" }
            java.time.LocalTime.of(hour.toInt() % 12 + if (half.lowercase() == "p") 12 else 0, minute.ifEmpty { "0" }.toInt())
        }
        date to time
    } catch (e: java.time.DateTimeException) {
        throw IllegalArgumentException("No such date: $text")
    }
}
