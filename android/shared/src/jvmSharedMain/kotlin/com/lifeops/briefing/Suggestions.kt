package com.lifeops.briefing

import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.namesSets
import com.lifeops.briefing.tasks.parseQuickAdd
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/*
 * What else a new task probably wants, from its title and the user's earlier tasks.
 * No model, no network, no location tracking. Each is only an offer to tap, and
 * without good evidence there is none.
 */

enum class Field { TAG, PLACE, HOURS, DUE, BREAKDOWN }

/** [value] is what the field takes; a due date is a [LocalDateTime] in ISO form. */
data class Suggestion(val field: Field, val value: String, val label: String)

/** What the form already holds; nothing is offered for a field that is filled. */
data class Filled(val tags: List<String> = emptyList(), val place: String = "", val hours: String = "", val due: Boolean = false)

/** A task this long, or this long with several pages or problems, is worth steps. */
private const val LARGE_MINUTES = 240L
private const val COUNTED_MINUTES = 60L

private val DAY = DateTimeFormatter.ofPattern("EEE MMM d", Locale.US)

fun suggestDetails(
    title: String,
    past: List<PastTask>,
    /** The estimate the form shows. */
    minutes: Long,
    filled: Filled,
    sets: HourSets,
    now: LocalDateTime,
    zone: ZoneId,
): List<Suggestion> {
    val words = titleWords(title)
    if (words.isEmpty()) return emptyList()
    val similar = past.filter { alike(words, titleWords(it.title)) }

    /** The value most of the similar tasks had: at least two in three of them. */
    fun usual(of: (PastTask) -> String?): String? {
        val (_, found) = similar.mapNotNull { task -> of(task)?.trim()?.takeIf { it.isNotEmpty() } }
            .groupBy { it.lowercase() }.maxByOrNull { it.value.size } ?: return null
        return found.last().takeIf { found.size * 3 >= similar.size * 2 }
    }

    /** A name used before, all of whose words are in the title. */
    fun named(of: (PastTask) -> String?): String? = past.mapNotNull { of(it)?.trim() }
        .filter { name -> titleWords(name).let { it.isNotEmpty() && words.containsAll(it) } }
        .maxByOrNull { it.length }

    val out = mutableListOf<Suggestion>()
    if (filled.due.not()) {
        (dueInTitle(title, now) ?: usualDue(similar, now, zone))
            ?.let { out += Suggestion(Field.DUE, it.toString(), "Due ${DAY.format(it)}") }
    }
    if (filled.tags.isEmpty()) {
        (usual { it.tags.firstOrNull() } ?: named { it.tags.firstOrNull() })
            ?.let { out += Suggestion(Field.TAG, it, "#$it") }
    }
    if (filled.place.isBlank()) {
        (usual { it.location } ?: named { it.location })?.let { out += Suggestion(Field.PLACE, it, "At $it") }
    }
    if (filled.hours.isBlank()) {
        usual { it.hoursSpec }?.takeIf { namesSets(it) }?.let { spec ->
            val names = sets.picked(spec).joinToString(", ") { it.name }
            if (names.isNotEmpty()) out += Suggestion(Field.HOURS, spec, "During $names")
        }
    }
    if (minutes >= LARGE_MINUTES || minutes >= COUNTED_MINUTES && (namedCount(title) ?: 0.0) >= 2) {
        out += Suggestion(Field.BREAKDOWN, "", "Break down")
    }
    return out
}

/** "essay due friday for Kim": a date the line reader leaves mid-title. */
private fun dueInTitle(title: String, now: LocalDateTime): LocalDateTime? {
    val words = title.take(500).split(Regex("\\s+")).map { it.trimEnd(',', '.', ';', ':', ')') }
    words.forEachIndexed { i, word ->
        if (word.lowercase() !in listOf("due", "by")) return@forEachIndexed
        for (end in minOf(words.size, i + 4) downTo i + 2) {
            val read = parseQuickAdd("task " + words.subList(i, end).joinToString(" "), now)
            if (read.title == "task" && read.deadline != null) return read.deadline
        }
    }
    return null
}

/** The next such day, where at least two similar tasks were all due on the same one. */
private fun usualDue(similar: List<PastTask>, now: LocalDateTime, zone: ZoneId): LocalDateTime? {
    val due = similar.mapNotNull { it.deadlineMillis }.distinct()
        .map { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), zone) }
    if (due.size < 2) return null
    val shared: Pair<DayOfWeek, LocalTime> = due.map { it.dayOfWeek to it.toLocalTime() }.distinct().singleOrNull()
        ?: return null
    val next = now.toLocalDate().with(TemporalAdjusters.nextOrSame(shared.first)).atTime(shared.second)
    return if (next > now) next else next.plusWeeks(1)
}
