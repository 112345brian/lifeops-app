package com.lifeops.briefing.data

import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private val WEEKDAY_CODES = listOf("MO", "TU", "WE", "TH", "FR", "SA", "SU")
private val BY_DAY = Regex("""([+-]?\d{1,3})?(MO|TU|WE|TH|FR|SA|SU)""")
private val PARTS = setOf("FREQ", "INTERVAL", "BYDAY", "BYMONTHDAY", "BYMONTH", "BYSETPOS", "UNTIL", "COUNT", "WKST")

/**
 * The repeat FlowSavvy writes as an RRULE, without or with its "RRULE:" prefix.
 * [anchor] is the series' due date. Null for anything [Recurrence] cannot follow
 * exactly (times of day, week or year numbers, mixed ordinals): no repeat is
 * better than a wrong one.
 */
fun recurrenceFromRrule(rrule: String?, anchor: LocalDate?, zone: ZoneId = ZoneId.systemDefault()): Recurrence? {
    if (rrule.isNullOrBlank()) return null
    val pairs = rrule.trim().uppercase().removePrefix("RRULE:").split(';').filter { it.isNotBlank() }
        .map { it.substringBefore('=').trim() to it.substringAfter('=', "").trim() }
    val parts = pairs.toMap()
    if (parts.size != pairs.size || !PARTS.containsAll(parts.keys)) return null

    /** Empty when absent; null when any entry is out of range. */
    fun numbers(name: String, range: IntRange): Set<Int>? {
        val text = parts[name] ?: return emptySet()
        val read = text.split(',').map { it.toIntOrNull()?.takeIf { n -> n != 0 && n in range } }
        return if (null in read) null else read.filterNotNull().toSet()
    }
    val every = parts["INTERVAL"]?.let { it.toIntOrNull() ?: return null } ?: 1
    if (every !in 1..1000) return null
    val monthDays = numbers("BYMONTHDAY", -31..31) ?: return null
    val months = numbers("BYMONTH", 1..12) ?: return null
    var positions = numbers("BYSETPOS", -366..366) ?: return null
    val byDay = parts["BYDAY"]?.split(',')?.map { BY_DAY.matchEntire(it.trim()) ?: return null }.orEmpty()
    val days = byDay.map { DayOfWeek.of(WEEKDAY_CODES.indexOf(it.groupValues[2]) + 1) }.toSet()
    val ordinals = byDay.map { it.groupValues[1] }
    if (ordinals.any { it.isNotEmpty() }) {
        // "2TU" is the second Tuesday. Ordinals on different weekdays have no form here.
        if (days.size != 1 || positions.isNotEmpty() || ordinals.any { it.isEmpty() }) return null
        positions = ordinals.map { it.toInt() }.toSet()
        if (0 in positions) return null
    }
    val weekStart = parts["WKST"]?.let { code ->
        WEEKDAY_CODES.indexOf(code).takeIf { it >= 0 }?.let { DayOfWeek.of(it + 1) } ?: return null
    } ?: DayOfWeek.MONDAY
    val count = parts["COUNT"]?.let { it.toIntOrNull()?.takeIf { n -> n in 1..100_000 } ?: return null }
    val until = parts["UNTIL"]?.let { untilDate(it, zone) ?: return null }

    val rule = when (parts["FREQ"]) {
        "DAILY" -> {
            if (monthDays.isNotEmpty() || months.isNotEmpty() || positions.isNotEmpty()) return null
            when {
                days.isEmpty() -> Recurrence(every, Recurrence.Unit.DAY)
                every != 1 -> return null
                days == DayOfWeek.entries.take(5).toSet() -> Recurrence(1, Recurrence.Unit.DAY, weekdays = true)
                else -> Recurrence(1, Recurrence.Unit.WEEK, days = days)
            }
        }
        "WEEKLY" -> {
            if (monthDays.isNotEmpty() || months.isNotEmpty() || positions.isNotEmpty()) return null
            Recurrence(every, Recurrence.Unit.WEEK, days = days, weekStart = weekStart)
        }
        "MONTHLY" -> {
            if (positions.isNotEmpty() && days.isEmpty() && monthDays.isEmpty()) return null
            val single = monthDays.singleOrNull()?.takeIf { it > 0 && days.isEmpty() && months.isEmpty() && positions.isEmpty() }
            when {
                single != null -> Recurrence(every, Recurrence.Unit.MONTH, single)
                else -> Recurrence(
                    every, Recurrence.Unit.MONTH, anchor?.dayOfMonth.takeIf { monthDays.isEmpty() && days.isEmpty() },
                    days = days, monthDays = monthDays, positions = positions, months = months,
                )
            }
        }
        "YEARLY" -> {
            // Without one named month these count through the whole year.
            if ((days.isNotEmpty() || positions.isNotEmpty()) && months.size != 1) return null
            if (positions.isNotEmpty() && days.isEmpty() && monthDays.isEmpty()) return null
            if (monthDays.isNotEmpty() && months.isEmpty()) return null
            Recurrence(
                every, Recurrence.Unit.YEAR,
                anchor?.dayOfMonth.takeIf { months.isNotEmpty() && monthDays.isEmpty() && days.isEmpty() },
                days = days, monthDays = monthDays, positions = positions, months = months,
            )
        }
        else -> return null
    }
    return rule.copy(count = count, until = until)
}

/** "20270131", "20270131T235959" or the same in UTC with a Z. */
private fun untilDate(text: String, zone: ZoneId): LocalDate? = try {
    val stamp = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")
    when {
        'T' !in text -> LocalDate.parse(text, DateTimeFormatter.BASIC_ISO_DATE)
        text.endsWith("Z") -> Instant.from(LocalDateTime.parse(text.dropLast(1), stamp).atOffset(ZoneOffset.UTC))
            .atZone(zone).toLocalDate()
        else -> LocalDateTime.parse(text, stamp).toLocalDate()
    }
} catch (e: DateTimeException) {
    null
}
